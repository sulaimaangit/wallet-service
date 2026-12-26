package dev.wallet;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** A refused request. Thrown inside a transaction, it also undoes everything done so far. */
public class ApiException extends ResponseStatusException {

	private ApiException(HttpStatus status, String message) {
		super(status, message);
	}

	public static ApiException badRequest(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, message);
	}

	public static ApiException unauthorized(String message) {
		return new ApiException(HttpStatus.UNAUTHORIZED, message);
	}

	public static ApiException notFound(String message) {
		return new ApiException(HttpStatus.NOT_FOUND, message);
	}

	public static ApiException conflict(String message) {
		return new ApiException(HttpStatus.CONFLICT, message);
	}

	public static ApiException unprocessable(String message) {
		return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, message);
	}

}
