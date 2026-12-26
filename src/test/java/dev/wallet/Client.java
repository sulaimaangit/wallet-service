package dev.wallet;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.util.UUID;

import com.jayway.jsonpath.JsonPath;

/** Talks to the API like an outside program, as one logged-in user. */
public class Client {

	private static final HttpClient http = HttpClient.newHttpClient();

	private final String address;

	private final String token;

	public Client(int port, String token) {
		this.address = "http://localhost:" + port;
		this.token = token;
	}

	/** Registers a new user and logs in. */
	public static Client newUser(int port) {
		var visitor = new Client(port, null);
		String credentials = """
				{"username": "user-%s", "password": "correct horse battery"}""".formatted(
				UUID.randomUUID().toString().substring(0, 8));
		visitor.post("/api/users", credentials);
		return new Client(port, visitor.post("/api/tokens", credentials).read("$.token"));
	}

	public UUID openAccount(long paise) {
		UUID id = UUID.fromString(post("/api/accounts", """
				{"name": "Test"}""").read("$.id"));
		if (paise > 0) {
			move(id + "/deposits", newKey(), paise);
		}
		return id;
	}

	public long balance(UUID account) {
		return ((Number) get("/api/accounts/" + account).read("$.balancePaise")).longValue();
	}

	/** @param path the account id and what to do, such as "{id}/deposits" */
	public Answer move(String path, String key, long paise) {
		return post("/api/accounts/" + path, """
				{"amountPaise": %d}""".formatted(paise), key);
	}

	public Answer transfer(UUID from, UUID to, String key, long paise) {
		return post("/api/accounts/" + from + "/transfers", """
				{"toAccount": "%s", "amountPaise": %d}""".formatted(to, paise), key);
	}

	public Answer get(String path) {
		return send(request(path).GET());
	}

	public Answer post(String path, String json) {
		return post(path, json, null);
	}

	public Answer post(String path, String json, String key) {
		var request = request(path).header("Content-Type", "application/json").POST(BodyPublishers.ofString(json));
		return send(key == null ? request : request.header("Idempotency-Key", key));
	}

	public static String newKey() {
		return UUID.randomUUID().toString();
	}

	private HttpRequest.Builder request(String path) {
		var request = HttpRequest.newBuilder(URI.create(address + path));
		return token == null ? request : request.header("Authorization", "Bearer " + token);
	}

	private static Answer send(HttpRequest.Builder request) {
		try {
			HttpResponse<String> response = http.send(request.build(), BodyHandlers.ofString());
			return new Answer(response.statusCode(), response.body());
		}
		catch (IOException ex) {
			throw new IllegalStateException(ex);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException(ex);
		}
	}

	public record Answer(int status, String body) {

		public <T> T read(String path) {
			return JsonPath.read(body, path);
		}

	}

}
