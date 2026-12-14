package org.esupportail.esupdssclient.dssclient;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.esupportail.esupdssclient.i18n.I18n;

import java.util.ArrayList;
import java.util.List;

/** Document metadata supplied by the associated server for visual comparison. */
public final class DssClientDocument {

	private final String name;
	private final String sha256;

	public DssClientDocument(String name, String sha256) {
		if (name == null || name.isBlank() || name.length() > 255
				|| name.codePoints().anyMatch(Character::isISOControl)
				|| sha256 == null || !sha256.matches("[0-9a-f]{64}")) {
			throw new IllegalArgumentException(I18n.text("signing.documents.invalid"));
		}
		this.name = name;
		this.sha256 = sha256;
	}

	public String getName() {
		return name;
	}

	public String getSha256() {
		return sha256;
	}

	public static List<List<DssClientDocument>> parse(JsonObject message, int signatureCount) {
		JsonElement element = message.get("documents");
		if (element == null || !element.isJsonArray() || signatureCount < 1 || signatureCount > 100) {
			throw new IllegalArgumentException(I18n.text("signing.documents.invalid"));
		}
		JsonArray documents = element.getAsJsonArray();
		if (documents.size() != signatureCount) {
			throw new IllegalArgumentException(I18n.text("signing.documents.invalid"));
		}
		List<List<DssClientDocument>> result = new ArrayList<>(signatureCount);
		for (JsonElement entry : documents) {
			if (!entry.isJsonArray() || entry.getAsJsonArray().isEmpty()) {
				throw new IllegalArgumentException(I18n.text("signing.documents.invalid"));
			}
			List<DssClientDocument> group = new ArrayList<>();
			for (JsonElement file : entry.getAsJsonArray()) {
				if (!file.isJsonObject()) {
					throw new IllegalArgumentException(I18n.text("signing.documents.invalid"));
				}
				JsonObject document = file.getAsJsonObject();
				group.add(new DssClientDocument(readString(document, "name"), readString(document, "sha256")));
			}
			result.add(List.copyOf(group));
		}
		return List.copyOf(result);
	}

	@Override
	public boolean equals(Object other) {
		if (!(other instanceof DssClientDocument)) {
			return false;
		}
		DssClientDocument document = (DssClientDocument) other;
		return name.equals(document.name) && sha256.equals(document.sha256);
	}

	@Override
	public int hashCode() {
		return java.util.Objects.hash(name, sha256);
	}

	private static String readString(JsonObject document, String key) {
		JsonElement value = document.get(key);
		if (value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) {
			return value.getAsString();
		}
		return null;
	}
}
