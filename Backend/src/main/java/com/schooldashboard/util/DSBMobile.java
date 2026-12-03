package com.schooldashboard.util;

/**
 * Unofficial DSBmobile API client used by School-Dashboard.
 *
 * <p>Attribution: The request/response extraction logic in this class is based on (and adapted
 * from) Sematre's open-source project "DSBmobile-API": https://github.com/Sematre/DSBmobile-API
 *
 * <p>Original work: © Sematre 2019, distributed under the MIT License (see upstream repository
 * LICENSE). This project includes a modified copy for integration into this backend.
 *
 * <p>Local adaptation changelog (School-Dashboard):
 *
 * <ul>
 *   <li>Networking hardening: explicit HTTP connect/read timeouts in data fetch requests.
 *   <li>Resource-safety updates: try-with-resources and explicit connection cleanup.
 *   <li>JDK modernization: replaced deprecated {@code new URL(String)} usage with
 *       {@code URI.create(...).toURL()}.
 *   <li>Code-style modernization: converted legacy switch statement to Java rule-switch syntax.
 *   <li>Cleanup: removed no-longer-needed deprecation suppressions.
 * </ul>
 *
 * @author Sematre
 */
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.Serializable;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

public class DSBMobile implements Serializable {

	private static final long serialVersionUID = -5265820858352981519L;
	private static final Gson gson = new GsonBuilder().disableHtmlEscaping().create();

	private static final int MAX_RESPONSE_CHARS = 4 * 1024 * 1024;
	private static final long RESPONSE_BUDGET_NANOS = Duration.ofSeconds(15).toNanos();

	public static final class ResultException extends RuntimeException {
		private final int resultCode;

		ResultException(int resultCode) {
			super("DSB rejected the request (result " + resultCode + ")");
			this.resultCode = resultCode;
		}

		public int resultCode() {
			return resultCode;
		}
	}

	private final HashMap<String, Object> args = new HashMap<>();

	public DSBMobile(String username, String password) {
		args.put("UserId", username);
		args.put("UserPw", password);
		args.put("Language", "de");

		args.put("Device", "Nexus 4");
		args.put("AppId", UUID.randomUUID().toString());
		args.put("AppVersion", "2.5.9");
		args.put("OsVersion", "27 8.1.0");

		args.put("PushId", "");
		args.put("BundleId", "de.heinekingmedia.dsbmobile");
	}

	public ArrayList<TimeTable> getTimeTables() {
		JsonObject mainObject = pullData();

		int resultCode = mainObject.get("Resultcode").getAsInt();
		if (resultCode != 0)
			throw new ResultException(resultCode);

		JsonObject contentObject = findJsonObjectByTitle(mainObject.get("ResultMenuItems").getAsJsonArray(), "Inhalte");
		Objects.requireNonNull(contentObject, "Server response doesn't contain content!");

		JsonObject tableObject = findJsonObjectByTitle(contentObject.get("Childs").getAsJsonArray(), "Pläne");
		Objects.requireNonNull(tableObject, "Server response doesn't contain a table!");

		ArrayList<TimeTable> tables = new ArrayList<>();
		for (JsonElement jElement : tableObject.get("Root").getAsJsonObject().get("Childs").getAsJsonArray()) {
			if (!jElement.isJsonObject())
				continue;
			JsonObject jObject = jElement.getAsJsonObject();

			UUID uuid = UUID.fromString(jObject.get("Id").getAsString());
			String groupName = jObject.get("Title").getAsString();
			String date = jObject.get("Date").getAsString();

			for (JsonElement jElementChild : jObject.get("Childs").getAsJsonArray()) {
				if (!jElementChild.isJsonObject())
					continue;
				JsonObject childObject = jElementChild.getAsJsonObject();

				String title = childObject.get("Title").getAsString();
				String detail = childObject.get("Detail").getAsString();

				tables.add(new TimeTable(uuid, groupName, date, title, detail));
			}
		}

		return tables;
	}

	public ArrayList<News> getNews() {
		JsonObject mainObject = pullData();

		int resultCode = mainObject.get("Resultcode").getAsInt();
		if (resultCode != 0)
			throw new ResultException(resultCode);

		JsonObject contentObject = findJsonObjectByTitle(mainObject.get("ResultMenuItems").getAsJsonArray(), "Inhalte");
		Objects.requireNonNull(contentObject, "Server response doesn't contain content!");

		JsonObject tableObject = findJsonObjectByTitle(contentObject.get("Childs").getAsJsonArray(), "News");
		Objects.requireNonNull(tableObject, "Server response doesn't contain news!");

		ArrayList<News> news = new ArrayList<>();
		for (JsonElement jElement : tableObject.get("Root").getAsJsonObject().get("Childs").getAsJsonArray()) {
			if (!jElement.isJsonObject())
				continue;
			JsonObject jObject = jElement.getAsJsonObject();

			UUID uuid = UUID.fromString(jObject.get("Id").getAsString());
			String date = jObject.get("Date").getAsString();

			String title = jObject.get("Title").getAsString();
			String detail = jObject.get("Detail").getAsString();

			news.add(new News(uuid, date, title, detail));
		}

		return news;
	}

	public JsonObject pullData() {
		HttpURLConnection connection = null;
		try {
			connection = openConnection(getEndpointUrl());
			connection.setRequestMethod("POST");
			connection.setInstanceFollowRedirects(false);
			connection.addRequestProperty("User-Agent",
					"Dalvik/2.1.0 (Linux; U; Android 8.1.0; Nexus 4 Build/OPM7.181205.001)");
			connection.addRequestProperty("Accept-Encoding", "gzip, deflate");
			connection.addRequestProperty("Content-Type", "application/json;charset=utf-8");
			connection.setConnectTimeout(5000);
			connection.setReadTimeout(10000);

			connection.setDoOutput(true);
			try (java.io.OutputStream out = connection.getOutputStream()) {
				out.write(packageArgs().getBytes(StandardCharsets.UTF_8));
			}

			StringBuilder builder = new StringBuilder();
			long startedAt = System.nanoTime();
			try (Reader in = new BufferedReader(
					new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8))) {
				char[] buffer = new char[8192];
				for (int count; (count = in.read(buffer)) != -1;) {
					if (builder.length() + count > MAX_RESPONSE_CHARS
							|| System.nanoTime() - startedAt > RESPONSE_BUDGET_NANOS) {
						throw new IOException("DSB response exceeded its budget");
					}
					builder.append(buffer, 0, count);
				}
			}

			JsonObject response = gson.fromJson(builder.toString(), JsonObject.class);
			return gson.fromJson(Base64.decompress(response.get("d").getAsString()), JsonObject.class);
		} catch (IOException e) {
			throw new RuntimeException("Unable to pull data from server!", e);
		} finally {
			if (connection != null) {
				connection.disconnect();
			}
		}
	}

	URL getEndpointUrl() throws IOException {
		return URI.create("https://www.dsbmobile.de/JsonHandler.ashx/GetData").toURL();
	}

	HttpURLConnection openConnection(URL url) throws IOException {
		return (HttpURLConnection) url.openConnection();
	}

	private String packageArgs() throws IOException {
		String date = getFormattedTime(new Date());
		args.put("Date", date);
		args.put("LastUpdate", date);

		HashMap<String, Object> innerArgs = new HashMap<>();
		// Escape credential values exactly once, in the JSON document inside the
		// compressed envelope.
		innerArgs.put("Data", Base64.encode(gson.toJson(args)));
		innerArgs.put("DataType", 1);

		HashMap<String, Object> outerArgs = new HashMap<>();
		outerArgs.put("req", innerArgs);
		return gson.toJson(outerArgs);
	}

	private JsonObject findJsonObjectByTitle(JsonArray sourceArray, String title) {
		for (JsonElement jElement : sourceArray) {
			if (!jElement.isJsonObject())
				continue;
			JsonObject jObject = jElement.getAsJsonObject();

			if (!jObject.has("Title"))
				continue;

			String objectTitle = jObject.get("Title").getAsString();
			if (objectTitle.equalsIgnoreCase(title))
				return jObject;
		}

		return null;
	}

	private String getFormattedTime(Date date) {
		return new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.ENGLISH).format(date);
	}

	public class TimeTable implements Serializable {

		private static final long serialVersionUID = 553852884423090700L;

		private UUID uuid = null;
		private String groupName = "";
		private String date = "";

		private String title = "";
		private String detail = "";

		public TimeTable(UUID uuid, String groupName, String date, String title, String detail) {
			this.uuid = uuid;
			this.groupName = groupName;
			this.date = date;

			this.title = title;
			this.detail = detail;
		}

		public UUID getUUID() {
			return uuid;
		}

		public String getGroupName() {
			return groupName;
		}

		public String getDate() {
			return date;
		}

		public String getTitle() {
			return title;
		}

		public String getDetail() {
			return detail;
		}
	}

	public class News implements Serializable {

		private static final long serialVersionUID = 2336407351548626614L;

		private UUID uuid = null;
		private String date = "";

		private String title = "";
		private String detail = "";

		public News(UUID uuid, String date, String title, String detail) {
			this.uuid = uuid;
			this.date = date;

			this.title = title;
			this.detail = detail;
		}

		public UUID getUUID() {
			return uuid;
		}

		public String getDate() {
			return date;
		}

		public String getTitle() {
			return title;
		}

		public String getDetail() {
			return detail;
		}
	}
}
