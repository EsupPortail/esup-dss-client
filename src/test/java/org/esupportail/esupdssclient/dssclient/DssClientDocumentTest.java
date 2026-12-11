package org.esupportail.esupdssclient.dssclient;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.*;

public class DssClientDocumentTest {

	@Test
	public void preservesNamesHashesAndOrder() {
		JsonObject message = message();
		List<List<DssClientDocument>> documents = DssClientDocument.parse(message, 2);
		assertEquals("convention.pdf", documents.get(0).get(0).getName());
		assertEquals("a".repeat(64), documents.get(0).get(0).getSha256());
		assertEquals("annexe.pdf", documents.get(1).get(0).getName());
		assertEquals("b".repeat(64), documents.get(1).get(0).getSha256());
	}

	@Test
	public void supportsSeveralFilesForOneSignature() {
		JsonObject message = message();
		JsonArray groups = message.getAsJsonArray("documents");
		groups.get(0).getAsJsonArray().add(groups.remove(1).getAsJsonArray().get(0));
		List<List<DssClientDocument>> documents = DssClientDocument.parse(message, 1);
		assertEquals(1, documents.size());
		assertEquals(2, documents.get(0).size());
		assertEquals("convention.pdf", documents.get(0).get(0).getName());
		assertEquals("annexe.pdf", documents.get(0).get(1).getName());
	}

	@Test(expected = IllegalArgumentException.class)
	public void rejectsEmptyGroup() {
		JsonObject message = message();
		message.getAsJsonArray("documents").set(0, new JsonArray());
		DssClientDocument.parse(message, 2);
	}

	@Test(expected = IllegalArgumentException.class)
	public void rejectsOldFlatContract() {
		JsonObject message = message();
		JsonArray groups = message.getAsJsonArray("documents");
		groups.set(0, groups.get(0).getAsJsonArray().get(0));
		DssClientDocument.parse(message, 2);
	}

	@Test(expected = IllegalArgumentException.class)
	public void rejectsMissingMetadata() {
		DssClientDocument.parse(new JsonObject(), 1);
	}

	@Test(expected = IllegalArgumentException.class)
	public void rejectsDifferentNumberOfSignatures() {
		DssClientDocument.parse(message(), 1);
	}

	@Test
	public void rejectsInvalidMetadata() {
		for (String name : List.of("", " ", "x".repeat(256), "first\nsecond.pdf")) {
			assertInvalid(name, "a".repeat(64));
		}
		for (String hash : List.of("", "a".repeat(63), "a".repeat(65), "A".repeat(64), "z".repeat(64))) {
			assertInvalid("document.pdf", hash);
		}
		JsonObject message = message();
		message.getAsJsonArray("documents").get(0).getAsJsonArray().get(0).getAsJsonObject().addProperty("name", 123);
		try {
			DssClientDocument.parse(message, 2);
			fail("Non-string metadata accepted");
		} catch (IllegalArgumentException expected) {
			assertNotNull(expected.getMessage());
		}
	}

	private void assertInvalid(String name, String hash) {
		try {
			new DssClientDocument(name, hash);
			fail("Invalid metadata accepted");
		} catch (IllegalArgumentException expected) {
			assertNotNull(expected.getMessage());
		}
	}

	private JsonObject message() {
		JsonArray documents = new JsonArray();
		JsonObject first = new JsonObject();
		first.addProperty("name", "convention.pdf");
		first.addProperty("sha256", "a".repeat(64));
		JsonArray firstGroup = new JsonArray();
		firstGroup.add(first);
		documents.add(firstGroup);
		JsonObject second = new JsonObject();
		second.addProperty("name", "annexe.pdf");
		second.addProperty("sha256", "b".repeat(64));
		JsonArray secondGroup = new JsonArray();
		secondGroup.add(second);
		documents.add(secondGroup);
		JsonObject message = new JsonObject();
		message.add("documents", documents);
		return message;
	}
}
