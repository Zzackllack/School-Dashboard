package com.schooldashboard.util;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

public class DSBMobileTest {

	private static class CloseTrackingInputStream extends ByteArrayInputStream {
		private boolean closed;

		CloseTrackingInputStream(byte[] buf) {
			super(buf);
		}

		@Override
		public void close() {
			closed = true;
		}

		boolean isClosed() {
			return closed;
		}
	}

	private static class CloseTrackingOutputStream extends ByteArrayOutputStream {
		private boolean closed;

		@Override
		public void close() {
			closed = true;
		}

		boolean isClosed() {
			return closed;
		}
	}

	private static class FakeHttpURLConnection extends HttpURLConnection {
		private final InputStream inputStream;
		private final OutputStream outputStream;
		private boolean disconnected;
		private int connectTimeout;
		private int readTimeout;

		FakeHttpURLConnection(URL url, InputStream inputStream, OutputStream outputStream) {
			super(url);
			this.inputStream = inputStream;
			this.outputStream = outputStream;
		}

		@Override
		public void disconnect() {
			disconnected = true;
		}

		@Override
		public boolean usingProxy() {
			return false;
		}

		@Override
		public void connect() {
		}

		@Override
		public OutputStream getOutputStream() {
			return outputStream;
		}

		@Override
		public InputStream getInputStream() {
			return inputStream;
		}

		@Override
		public void setConnectTimeout(int timeout) {
			this.connectTimeout = timeout;
		}

		@Override
		public void setReadTimeout(int timeout) {
			this.readTimeout = timeout;
		}

		int getConnectTimeoutValue() {
			return connectTimeout;
		}

		int getReadTimeoutValue() {
			return readTimeout;
		}

		boolean isDisconnected() {
			return disconnected;
		}
	}

	private static class ConnectionDSBMobile extends DSBMobile {
		private final HttpURLConnection connection;
		private final URL endpoint;

		ConnectionDSBMobile(HttpURLConnection connection, URL endpoint) {
			super("u", "p");
			this.connection = connection;
			this.endpoint = endpoint;
		}

		@Override
		HttpURLConnection openConnection(URL url) {
			return connection;
		}

		@Override
		URL getEndpointUrl() {
			return endpoint;
		}
	}

	private static class MockDSBMobile extends DSBMobile {
		private final JsonObject data;

		MockDSBMobile(JsonObject data) {
			super("u", "p");
			this.data = data;
		}

		@Override
		public JsonObject pullData() {
			return data;
		}
	}

	private JsonObject createData() {
		JsonObject childTable = new JsonObject();
		childTable.addProperty("Id", UUID.randomUUID().toString());
		childTable.addProperty("Title", "grp");
		childTable.addProperty("Date", "2024-01-01");
		JsonObject detailChild = new JsonObject();
		detailChild.addProperty("Title", "t1");
		detailChild.addProperty("Detail", "d1");
		JsonArray childArr = new JsonArray();
		childArr.add(detailChild);
		childTable.add("Childs", childArr);

		JsonObject root = new JsonObject();
		JsonArray rootChilds = new JsonArray();
		rootChilds.add(childTable);
		root.add("Childs", rootChilds);

		JsonObject planObj = new JsonObject();
		planObj.addProperty("Title", "Pläne");
		planObj.add("Root", root);
		JsonArray plansChild = new JsonArray();
		plansChild.add(planObj);

		JsonObject newsItem = new JsonObject();
		newsItem.addProperty("Id", UUID.randomUUID().toString());
		newsItem.addProperty("Date", "2024-01-01");
		newsItem.addProperty("Title", "n1");
		newsItem.addProperty("Detail", "d2");
		JsonObject newsRoot = new JsonObject();
		JsonArray newsChilds = new JsonArray();
		newsChilds.add(newsItem);
		newsRoot.add("Childs", newsChilds);
		JsonObject newsObj = new JsonObject();
		newsObj.addProperty("Title", "News");
		newsObj.add("Root", newsRoot);
		plansChild.add(newsObj);

		JsonObject content = new JsonObject();
		content.addProperty("Title", "Inhalte");
		content.add("Childs", plansChild);
		JsonArray menu = new JsonArray();
		menu.add(content);

		JsonObject main = new JsonObject();
		main.addProperty("Resultcode", 0);
		main.add("ResultMenuItems", menu);
		return main;
	}

	@Test
	public void getTimeTablesParsesData() {
		MockDSBMobile mobile = new MockDSBMobile(createData());
		List<DSBMobile.TimeTable> tables = mobile.getTimeTables();
		assertEquals(1, tables.size());
		assertEquals("t1", tables.get(0).getTitle());
	}

	@Test
	public void getNewsParsesData() {
		MockDSBMobile mobile = new MockDSBMobile(createData());
		List<DSBMobile.News> news = mobile.getNews();
		assertEquals(1, news.size());
		assertEquals("n1", news.get(0).getTitle());
	}

	@Test
	public void providerRejectionExposesOnlyItsNumericResultCode() {
		JsonObject response = new JsonObject();
		response.addProperty("Resultcode", 1);

		DSBMobile.ResultException failure = assertThrows(DSBMobile.ResultException.class,
				() -> new MockDSBMobile(response).getTimeTables());

		assertEquals(1, failure.resultCode());
		assertEquals("DSB rejected the request (result 1)", failure.getMessage());
	}

	@Test
	public void helpersViaReflection() throws Exception {
		DSBMobile mobile = new DSBMobile("u", "p");
		Method format = DSBMobile.class.getDeclaredMethod("getFormattedTime", java.util.Date.class);
		format.setAccessible(true);
		java.util.Date d = new java.util.Date(0);
		String formatted = (String) format.invoke(mobile, d);
		java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ",
				java.util.Locale.ENGLISH);
		assertEquals(f.format(d), formatted);

		Method find = DSBMobile.class.getDeclaredMethod("findJsonObjectByTitle", JsonArray.class, String.class);
		find.setAccessible(true);
		JsonArray arr = new JsonArray();
		JsonObject one = new JsonObject();
		one.addProperty("Title", "a");
		arr.add(one);
		assertEquals(one, find.invoke(mobile, arr, "a"));
	}

	@Test
	public void pullDataPreservesPasswordCharactersThroughTheDsbEnvelope() throws Exception {
		String password = "fixture\\backslash\"quote<&ä";
		CloseTrackingOutputStream sent = new CloseTrackingOutputStream();
		JsonObject response = new JsonObject();
		response.addProperty("d", Base64.encode("{\"Result\":\"ok\"}"));
		FakeHttpURLConnection connection = new FakeHttpURLConnection(URI.create("http://localhost/test").toURL(),
				new CloseTrackingInputStream(response.toString().getBytes(StandardCharsets.UTF_8)), sent);
		DSBMobile mobile = new DSBMobile("fixture-user", password) {
			@Override
			HttpURLConnection openConnection(URL url) {
				return connection;
			}
		};

		mobile.pullData();

		JsonObject request = JsonParser.parseString(sent.toString(StandardCharsets.UTF_8)).getAsJsonObject()
				.getAsJsonObject("req");
		String innerJson = Base64.decompress(request.get("Data").getAsString());
		assertEquals(password, JsonParser.parseString(innerJson).getAsJsonObject().get("UserPw").getAsString());
	}

	@Test
	public void pullDataAppliesTimeoutsAndClosesResources() throws Exception {
		CloseTrackingOutputStream outputStream = new CloseTrackingOutputStream();
		JsonObject response = new JsonObject();
		response.addProperty("d", Base64.encode("{\"Result\":\"ok\"}"));
		String payload = response.toString();
		CloseTrackingInputStream inputStream = new CloseTrackingInputStream(payload.getBytes(StandardCharsets.UTF_8));
		FakeHttpURLConnection connection = new FakeHttpURLConnection(URI.create("http://localhost/test").toURL(),
				inputStream, outputStream);

		DSBMobile mobile = new ConnectionDSBMobile(connection, connection.getURL());
		JsonObject result = mobile.pullData();

		assertEquals("ok", result.get("Result").getAsString());
		assertEquals(5000, connection.getConnectTimeoutValue());
		assertEquals(10000, connection.getReadTimeoutValue());
		assertTrue(outputStream.isClosed());
		assertTrue(inputStream.isClosed());
		assertTrue(connection.isDisconnected());
	}

	@Test
	public void pullDataStopsReadingAnOversizedResponseAndDisconnects() throws Exception {
		byte[] oversizedPayload = new byte[4 * 1024 * 1024 + 128];
		java.util.Arrays.fill(oversizedPayload, (byte) ' ');
		CloseTrackingInputStream inputStream = new CloseTrackingInputStream(oversizedPayload);
		FakeHttpURLConnection connection = new FakeHttpURLConnection(URI.create("http://localhost/test").toURL(),
				inputStream, new CloseTrackingOutputStream());
		DSBMobile mobile = new ConnectionDSBMobile(connection, connection.getURL());

		RuntimeException failure = assertThrows(RuntimeException.class, mobile::pullData);

		assertFalse(failure.getMessage().contains("localhost"));
		assertEquals("DSB response exceeded its budget", failure.getCause().getMessage());
		assertTrue(inputStream.isClosed());
		assertTrue(connection.isDisconnected());
	}

	@Test
	public void pullDataParsesResponseFromServer() throws Exception {
		JsonObject response = new JsonObject();
		response.addProperty("d", Base64.encode("{\"Result\":\"ok\"}"));
		String payload = response.toString();
		HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
		server.createContext("/test", exchange -> {
			byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(200, bytes.length);
			try (OutputStream out = exchange.getResponseBody()) {
				out.write(bytes);
			}
		});
		server.start();

		try {
			URL endpoint = URI.create("http://localhost:" + server.getAddress().getPort() + "/test").toURL();
			DSBMobile mobile = new DSBMobile("u", "p") {
				@Override
				URL getEndpointUrl() {
					return endpoint;
				}
			};
			JsonObject result = mobile.pullData();
			assertEquals("ok", result.get("Result").getAsString());
		} finally {
			server.stop(0);
		}
	}
}
