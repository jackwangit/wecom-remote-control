package com.androidyc.wecomtimer;

import android.os.SystemClock;
import android.util.Log;

import com.nimbusds.srp6.SRP6Exception;
import com.nimbusds.srp6.SRP6ServerSession;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStreamReader;
import java.math.BigInteger;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import javax.net.ssl.SSLException;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;

final class LanRemoteServer implements AutoCloseable {
	static final int PORT = 9876;
	private static final String QUERY = "WECOM_DISCOVER_V1 ";
	private static final int MAX_CONNECTIONS = 8;
	private static final int MAX_FAILURES = 5;
	private static final long FAILURE_WINDOW_MS = 60_000;
	private static final int AUTH_TIMEOUT_MS = 6_000;

	interface ChannelHandler {
		void open(String channel, SSLSocket socket, BufferedReader reader) throws Exception;
	}

	private final LanPairingSettings.Credentials credentials;
	private final String deviceName;
	private final ChannelHandler handler;
	private final SSLServerSocket listener;
	private final DatagramSocket discovery;
	private final Set<SSLSocket> connections = ConcurrentHashMap.newKeySet();
	private volatile boolean running = true;
	private long windowUntil;
	private int failures;

	LanRemoteServer(LanPairingSettings.Credentials credentials, String deviceName, ChannelHandler handler) throws IOException {
		this.credentials = credentials;
		this.deviceName = deviceName;
		this.handler = handler;
		listener = (SSLServerSocket) credentials.tls().getServerSocketFactory().createServerSocket();
		DatagramSocket udp = null;
		try {
			listener.setEnabledProtocols(Arrays.stream(listener.getSupportedProtocols())
				.filter(protocol -> protocol.equals("TLSv1.3") || protocol.equals("TLSv1.2"))
				.toArray(String[]::new));
			listener.setReuseAddress(true);
			listener.bind(new InetSocketAddress(PORT));
			udp = new DatagramSocket(null);
			udp.setReuseAddress(true);
			udp.bind(new InetSocketAddress(PORT));
		} catch (IOException error) {
			if (udp != null) udp.close();
			listener.close();
			throw error;
		}
		discovery = udp;
		new Thread(this::accept, "rc-lan-accept").start();
		new Thread(this::discover, "rc-lan-discovery").start();
	}

	private void discover() {
		while (running) {
			try {
				byte[] buffer = new byte[96];
				DatagramPacket request = new DatagramPacket(buffer, buffer.length);
				discovery.receive(request);
				String message = new String(buffer, 0, request.getLength(), StandardCharsets.US_ASCII);
				if (message.startsWith(QUERY) && message.substring(QUERY.length()).matches("[0-9a-f]{24}")) {
					byte[] reply = new JSONObject().put("type", "wecom-remote-v1")
						.put("nonce", message.substring(QUERY.length())).put("name", deviceName)
						.toString().getBytes(StandardCharsets.UTF_8);
					discovery.send(new DatagramPacket(reply, reply.length, request.getSocketAddress()));
				}
			} catch (Exception error) {
				if (running) Log.w(TaskScheduler.LOG_TAG, "LAN discovery stopped", error);
				return;
			}
		}
	}

	private void accept() {
		while (running) {
			try {
				SSLSocket socket = (SSLSocket) listener.accept();
				synchronized (this) {
					if (!running || connections.size() >= MAX_CONNECTIONS) {
						closeSocket(socket);
						continue;
					}
					connections.add(socket);
				}
				new Thread(() -> authenticate(socket), "rc-lan-client").start();
			} catch (IOException error) {
				if (running) Log.w(TaskScheduler.LOG_TAG, "LAN listener stopped", error);
				return;
			}
		}
	}

	private void authenticate(SSLSocket socket) {
		try (socket; BufferedReader reader = new BufferedReader(
			new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))) {
			socket.setTcpNoDelay(true);
			socket.setSoTimeout(AUTH_TIMEOUT_MS);
			try {
				socket.startHandshake();
			} catch (SSLException error) {
				if (running) Log.d(TaskScheduler.LOG_TAG, "LAN TLS handshake failed: " + error.getMessage());
				return;
			}
			long deadline = SystemClock.elapsedRealtime() + AUTH_TIMEOUT_MS;
			JSONObject hello = readMessage(socket, reader, deadline);
			String channel = hello.optString("channel");
			if (!"pair-v1".equals(hello.optString("type")) || (!"video".equals(channel) && !"control".equals(channel))) return;
			if (isRateLimited()) {
				writeMessage(socket, new JSONObject().put("error", "rate-limit"));
				return;
			}
			SRP6ServerSession session = new SRP6ServerSession(LanPairingSettings.SRP);
			BigInteger challenge = session.step1(LanPairingSettings.IDENTITY, credentials.salt(), credentials.verifier());
			writeMessage(socket, new JSONObject().put("salt", credentials.salt().toString(16))
				.put("challenge", challenge.toString(16)));
			JSONObject proof = readMessage(socket, reader, deadline);
			BigInteger result;
			try {
				result = session.step2(readHex(proof, "publicKey", 512), readHex(proof, "proof", 64));
			} catch (SRP6Exception | IllegalArgumentException error) {
				recordFailure();
				writeMessage(socket, new JSONObject().put("error", "invalid-pin"));
				return;
			}
			writeMessage(socket, new JSONObject().put("proof", result.toString(16)));
			if (running && "ready".equals(readMessage(socket, reader, SystemClock.elapsedRealtime() + AUTH_TIMEOUT_MS).optString("type"))) {
				socket.setSoTimeout(0);
				handler.open(channel, socket, reader);
			}
		} catch (Exception ignored) {
			// An interrupted or incomplete handshake never reaches either channel.
		} finally {
			connections.remove(socket);
		}
	}

	private static JSONObject readMessage(SSLSocket socket, BufferedReader reader, long deadline) throws Exception {
		StringBuilder message = new StringBuilder();
		while (message.length() < 1024) {
			long remaining = deadline - SystemClock.elapsedRealtime();
			if (remaining <= 0) throw new IOException("Pairing timed out");
			socket.setSoTimeout((int) remaining);
			int character = reader.read();
			if (character == -1) throw new EOFException();
			if (character == '\n') return new JSONObject(message.toString());
			message.append((char) character);
		}
		throw new IOException("Pairing message too large");
	}

	private static BigInteger readHex(JSONObject message, String name, int maxLength) {
		String value = message.optString(name);
		if (value.length() > maxLength || !value.matches("[0-9a-f]+")) {
			throw new IllegalArgumentException("Invalid pairing proof");
		}
		return new BigInteger(value, 16);
	}

	private static void writeMessage(SSLSocket socket, JSONObject message) throws IOException {
		socket.getOutputStream().write((message + "\n").getBytes(StandardCharsets.UTF_8));
		socket.getOutputStream().flush();
	}

	private synchronized boolean isRateLimited() {
		if (SystemClock.elapsedRealtime() >= windowUntil) {
			failures = 0;
		}
		return failures >= MAX_FAILURES;
	}

	private synchronized void recordFailure() {
		if (SystemClock.elapsedRealtime() >= windowUntil) {
			failures = 0;
			windowUntil = SystemClock.elapsedRealtime() + FAILURE_WINDOW_MS;
		}
		failures++;
	}

	@Override
	public synchronized void close() {
		running = false;
		discovery.close();
		try { listener.close(); } catch (IOException ignored) { }
		for (SSLSocket socket : connections) closeSocket(socket);
	}

	private static void closeSocket(SSLSocket socket) {
		try { socket.close(); } catch (IOException ignored) { }
	}
}
