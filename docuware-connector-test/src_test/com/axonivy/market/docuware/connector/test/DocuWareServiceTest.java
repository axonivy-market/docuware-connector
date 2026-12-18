package com.axonivy.market.docuware.connector.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

import jakarta.ws.rs.client.ClientBuilder;

import org.junit.jupiter.api.Test;

import com.axonivy.connector.docuware.connector.DocuWareService;
import com.axonivy.market.docuware.connector.constants.DocuwareTestConstants;
import com.sun.net.httpserver.HttpServer;

import ch.ivyteam.ivy.bpm.error.BpmError;
import ch.ivyteam.ivy.environment.IvyTest;

@IvyTest
public class DocuWareServiceTest extends DocuWareConnectorTest {
	private static final String PLAINTEXT = "p=IV&play=123&fc=abc&lct=veryfast";
	private static final String GENERIC_ERROR = "DocuWare Service call failed";

	@Test
	void testEncryptAndDecrypt() {
		String encrypt = DocuWareService.get().dwEncrypt(DocuwareTestConstants.CONFIG_KEY_TEST, PLAINTEXT);
		assertNotNull(encrypt);

		String decrypt = DocuWareService.get().dwDecrypt(DocuwareTestConstants.CONFIG_KEY_TEST, encrypt);
		assertEquals(PLAINTEXT, decrypt);
	}

	@Test
	void preservesDocuWareErrorMessage() throws IOException {
		assertCallFailed("<Error><Message>Document not found</Message></Error>", "Document not found");
	}

	@Test
	void rejectsDoctypeInErrorResponse() throws IOException {
		assertCallFailed("<!DOCTYPE Error><Error><Message>Document not found</Message></Error>", GENERIC_ERROR);
	}

	@Test
	void usesGenericErrorForMalformedXml() throws IOException {
		assertCallFailed("<Error><Message>Incomplete", GENERIC_ERROR);
	}

	@Test
	void usesGenericErrorForEmptyMessage() throws IOException {
		assertCallFailed("<Error><Message/></Error>", GENERIC_ERROR);
	}

	private static void assertCallFailed(String xml, String expectedMessage) throws IOException {
		var body = xml.getBytes(StandardCharsets.UTF_8);
		var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", exchange -> {
			try (exchange) {
				exchange.getResponseHeaders().set("Content-Type", "application/xml; charset=UTF-8");
				exchange.sendResponseHeaders(502, body.length);
				exchange.getResponseBody().write(body);
			}
		});
		server.start();
		try (var client = ClientBuilder.newBuilder().connectTimeout(5, TimeUnit.SECONDS)
				.readTimeout(5, TimeUnit.SECONDS).build();
				var response = client.target("http://127.0.0.1:" + server.getAddress().getPort()).request().get()) {
			var error = assertThrows(BpmError.class, () -> DocuWareService.get().throwErrorIfUnsuccessful(response));
			assertEquals("docuware:connector:callfailed", error.getErrorCode());
			assertEquals(502, error.getAttribute(DocuWareService.RESPONSE_STATUS_CODE_ATTRIBUTE));
			assertEquals(expectedMessage, error.getMessage());
		} finally {
			server.stop(0);
		}
	}
}
