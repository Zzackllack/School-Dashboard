package com.schooldashboard.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.schooldashboard.integration.IntegrationFailure;
import com.schooldashboard.model.ParsedPlanDocument;
import com.schooldashboard.model.SubstitutionPlan;
import com.schooldashboard.util.DSBMobile;
import com.schooldashboard.util.DSBMobile.TimeTable;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = "spring.task.scheduling.enabled=false")
class SubstitutionPlanParserServiceIntegrationTest {

	private static HttpServer server;
	private static String baseUrl;

	private static final String NEWS_HTML = "<html><table class='info'>"
			+ "<tr class='info'><td>Nachrichten zum Tag</td></tr>"
			+ "<tr class='info'><td>Unterrichtsfrei 4-12 Std.</td></tr>"
			+ "<tr class='info'><td>Die Sportflächen sind gesperrt.</td></tr></table>"
			+ "<table class='mon_list'><tr class='list'><th>Klasse</th><th>Stunde</th><th>Text</th></tr>"
			+ "</table></html>";

	private static final String GROUPED_HTML = "<html><div class='mon_title'>16.09.2026 Mittwoch</div>"
			+ "<table class='mon_list'><tr class='list'><th>Stunde</th><th>Vertreter</th><th>Fach</th>"
			+ "<th>Raum</th><th>Art</th><th>Text</th></tr>"
			+ "<tr class='list odd'><td class='inline_header' colspan='6'>08b Oberstufe</td></tr>"
			+ "<tr class='list even'><td>4</td><td>Nguyen</td><td>Mathe</td><td>R-101</td><td>Vertr.</td>"
			+ "<td>Material</td></tr></table></html>";

	private static final String EXPLICIT_MIXED_HTML = "<html><div class='mon_title'>19.09.2026</div>"
			+ "<table class='mon_list'><tr class='list'><th>Klasse</th><th>Stunde</th><th>Text</th></tr>"
			+ "<tr class='list odd'><td></td><td>1</td><td>orphan</td></tr>"
			+ "<tr class='list even'><td>10a</td><td>2</td><td>valid</td></tr></table></html>";

	private static final String GROUPED_INVALID_HTML = "<html><div class='mon_title'>19.09.2026</div>"
			+ "<table class='mon_list'><tr class='list'><th>Stunde</th><th>Text</th></tr>"
			+ "<tr class='list odd'><td class='inline_header' colspan='2'>10a</td></tr>"
			+ "<tr class='list even'><td>1</td><td>valid</td></tr>"
			+ "<tr class='list odd'><td class='inline_header' colspan='2'> </td></tr>"
			+ "<tr class='list even'><td>2</td><td>orphan</td></tr></table></html>";

	@Autowired
	private SubstitutionPlanParserService parserService;

	@Autowired
	private SubstitutionPlanService substitutionPlanService;

	@BeforeAll
	static void startServer() throws IOException {
		server = HttpServer.create(new InetSocketAddress(0), 0);
		serve("/news", NEWS_HTML);
		serve("/grouped", GROUPED_HTML);
		serve("/explicit-mixed", EXPLICIT_MIXED_HTML);
		serve("/grouped-invalid", GROUPED_INVALID_HTML);
		server.createContext("/redirect", exchange -> {
			exchange.getResponseHeaders().set("Location", "/grouped");
			exchange.sendResponseHeaders(302, -1);
			exchange.close();
		});
		server.start();
		baseUrl = "http://localhost:" + server.getAddress().getPort();
	}

	private static void serve(String path, String html) {
		server.createContext(path, exchange -> {
			byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
			exchange.sendResponseHeaders(200, bytes.length);
			try (OutputStream out = exchange.getResponseBody()) {
				out.write(bytes);
			}
		});
	}

	@AfterAll
	static void stopServer() {
		if (server != null) {
			server.stop(0);
		}
	}

	@Test
	void parsesNewsFromInfoRowsOverHttp() {
		SubstitutionPlan plan = parserService.parseSubstitutionPlanFromUrl(baseUrl + "/news");
		assertEquals(List.of("Unterrichtsfrei 4-12 Std.", "Die Sportflächen sind gesperrt."),
				plan.getNews().getNewsItems());
	}

	@Test
	void parsesGroupedRowsOverHttpAndRetainsDiagnostics() {
		ParsedPlanDocument parsed = parserService.parsePlanDocumentFromUrl(baseUrl + "/grouped");

		assertEquals("8b", parsed.getPlan().getEntries().getFirst().getClasses());
		assertEquals("Material", parsed.getPlan().getEntries().getFirst().getComment());
		assertEquals("VALID", parsed.getDiagnostics().getStatus().name());
	}

	@Test
	void keepsValidExplicitRowsWhileSkippingClasslessRows() {
		SubstitutionPlan plan = parserService.parseSubstitutionPlanFromUrl(baseUrl + "/explicit-mixed");

		assertEquals(1, plan.getEntries().size());
		assertEquals("10a", plan.getEntries().getFirst().getClasses());
		assertEquals("2", plan.getEntries().getFirst().getPeriod());
	}

	@Test
	void refusesRedirectsBeforeReadingAnotherTarget() {
		assertThrows(RuntimeException.class, () -> parserService.parsePlanDocumentFromUrl(baseUrl + "/redirect"));
	}

	@Test
	void publicationPreparationRejectsStructurallyInvalidGroupedRows() {
		TimeTable table = new DSBMobile("", "").new TimeTable(UUID.randomUUID(), "heute", "", "",
				baseUrl + "/grouped-invalid");

		IntegrationFailure failure = assertThrows(IntegrationFailure.class,
				() -> substitutionPlanService.prepare(List.of(table)));

		assertEquals(IntegrationFailure.Code.INVALID_SOURCE_DATA, failure.code());
		assertTrue(failure.getMessage().contains("usable data"));
	}
}
