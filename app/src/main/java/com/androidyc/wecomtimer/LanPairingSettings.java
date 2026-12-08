package com.androidyc.wecomtimer;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import com.nimbusds.srp6.SRP6CryptoParams;
import com.nimbusds.srp6.SRP6VerifierGenerator;

import java.math.BigInteger;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.spec.ECGenParameterSpec;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.security.auth.x500.X500Principal;

final class LanPairingSettings {
	static final String CREDENTIALS = "credentials";
	static final String IDENTITY = "WeComRemote-LAN-v1";
	static final SRP6CryptoParams SRP = SRP6CryptoParams.getInstance(2048, "SHA-256");
	private static final String ALIAS = "wecom-remote-lan-tls-v2";
	private static final String CREDENTIAL_VERSION = "2:";
	private static final String PROVIDER = "AndroidKeyStore";
	private final SharedPreferences preferences;

	LanPairingSettings(Context context) {
		preferences = context.getSharedPreferences("lan_pairing", Context.MODE_PRIVATE);
	}

	SharedPreferences preferences() {
		return preferences;
	}

	boolean configured() {
		return preferences.getString(CREDENTIALS, "").startsWith(CREDENTIAL_VERSION);
	}

	boolean needsNewPin() {
		return preferences.contains(CREDENTIALS) && !configured();
	}

	void save(String pin) throws Exception {
		if (!pin.matches("[0-9]{4}")) {
			throw new IllegalArgumentException("PIN must have four digits");
		}
		KeyStore keys = loadKeyStore();
		if (!keys.containsAlias(ALIAS)) {
			KeyPairGenerator generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, PROVIDER);
			generator.initialize(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
				.setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
				// Conscrypt can hash the TLS transcript before it calls the KeyStore signer.
				.setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256)
				.setCertificateSubject(new X500Principal("CN=WeComRemote"))
				.build());
			generator.generateKeyPair();
			keys = loadKeyStore();
		}
		String fingerprint = fingerprint(keys);
		SRP6VerifierGenerator generator = new SRP6VerifierGenerator(SRP);
		BigInteger salt = new BigInteger(1, generator.generateRandomSalt(32));
		// The verifier is specific to the certificate presented by this phone.
		BigInteger verifier = generator.generateVerifier(salt, IDENTITY, fingerprint + ":" + pin);
		preferences.edit().putString(CREDENTIALS,
			CREDENTIAL_VERSION + fingerprint + ":" + salt.toString(16) + ":" + verifier.toString(16)).apply();
	}

	void clear() {
		preferences.edit().remove(CREDENTIALS).apply();
	}

	Credentials load() throws Exception {
		String stored = preferences.getString(CREDENTIALS, "");
		if (!stored.startsWith(CREDENTIAL_VERSION)) {
			return null;
		}
		String[] fields = stored.substring(CREDENTIAL_VERSION.length()).split(":");
		KeyStore keys = loadKeyStore();
		if (fields.length != 3 || !keys.containsAlias(ALIAS) || !fields[0].equals(fingerprint(keys))) {
			throw new IllegalStateException("Pairing credentials must be set again");
		}
		KeyManagerFactory factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
		factory.init(keys, null);
		SSLContext tls = SSLContext.getInstance("TLS");
		tls.init(factory.getKeyManagers(), null, null);
		return new Credentials(tls, new BigInteger(fields[1], 16), new BigInteger(fields[2], 16));
	}

	private static KeyStore loadKeyStore() throws Exception {
		KeyStore keys = KeyStore.getInstance(PROVIDER);
		keys.load(null);
		return keys;
	}

	private static String fingerprint(KeyStore keys) throws Exception {
		byte[] digest = MessageDigest.getInstance("SHA-256").digest(keys.getCertificate(ALIAS).getEncoded());
		StringBuilder hex = new StringBuilder(digest.length * 2);
		for (byte value : digest) {
			hex.append(Character.forDigit((value >>> 4) & 15, 16));
			hex.append(Character.forDigit(value & 15, 16));
		}
		return hex.toString();
	}

	record Credentials(SSLContext tls, BigInteger salt, BigInteger verifier) { }
}
