package com.schooldashboard.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;

import com.schooldashboard.integration.IntegrationFailure;
import com.schooldashboard.model.ParsedPlanDocument;
import com.schooldashboard.model.PlanParseDiagnostics;
import com.schooldashboard.model.SubstitutionEntry;
import com.schooldashboard.model.SubstitutionPlan;
import com.schooldashboard.util.DSBMobile;
import com.schooldashboard.util.DSBMobile.TimeTable;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SubstitutionPlanServiceTest {

	private SubstitutionPlanParserService parser;
	private SubstitutionPlanPersistenceService persistence;
	private SubstitutionPlanService service;

	@BeforeEach
	void setUp() {
		parser = mock(SubstitutionPlanParserService.class);
		persistence = mock(SubstitutionPlanPersistenceService.class);
		service = new SubstitutionPlanService(parser, persistence);
	}

	@Test
	void prepareCombinesPagesInStableOrderAndDeduplicatesNews() {
		UUID uuid = UUID.randomUUID();
		TimeTable pageOne = timetable(uuid, "heute", "https://source/page-1.html");
		TimeTable pageTwo = timetable(uuid, "heute", "https://source/page-2.html");
		when(parser.parsePlanDocumentFromUrl(pageOne.getDetail(), 7_500)).thenReturn(parsed(plan("1", "announcement")));
		when(parser.parsePlanDocumentFromUrl(pageTwo.getDetail(), 7_500)).thenReturn(parsed(plan("2", "announcement")));

		SubstitutionPlanService.PreparedPlans prepared = service.prepare(List.of(pageTwo, pageOne));

		assertEquals(1, prepared.plans().size());
		assertEquals(List.of("1", "2"),
				prepared.plans().getFirst().getEntries().stream().map(SubstitutionEntry::getPeriod).toList());
		assertEquals(List.of("announcement"), prepared.plans().getFirst().getNews().getNewsItems());
		verify(persistence, never()).store(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
				org.mockito.ArgumentMatchers.any());
	}

	@Test
	void prepareSortsTodayBeforeTomorrow() {
		UUID todayId = UUID.randomUUID();
		UUID tomorrowId = UUID.randomUUID();
		TimeTable today = timetable(todayId, "heute", "https://source/today.html");
		TimeTable tomorrow = timetable(tomorrowId, "morgen", "https://source/tomorrow.html");
		when(parser.parsePlanDocumentFromUrl(today.getDetail(), 7_500)).thenReturn(parsed(plan("1", null)));
		when(parser.parsePlanDocumentFromUrl(tomorrow.getDetail(), 7_500)).thenReturn(parsed(plan("2", null)));

		var prepared = service.prepare(List.of(tomorrow, today));

		assertEquals(1, prepared.plans().get(0).getSortPriority());
		assertEquals(2, prepared.plans().get(1).getSortPriority());
	}

	@Test
	void rejectsIncompleteAdvertisedPageSet() {
		UUID uuid = UUID.randomUUID();
		TimeTable page = timetable(uuid, "heute", "https://source/page-1.html");
		when(parser.parsePlanDocumentFromUrl(page.getDetail(), 7_500))
				.thenReturn(new ParsedPlanDocument(plan("1", null), "<html></html>", diagnostics(1, 2)));

		IntegrationFailure failure = assertThrows(IntegrationFailure.class, () -> service.prepare(List.of(page)));

		assertEquals(IntegrationFailure.Code.INVALID_SOURCE_DATA, failure.code());
	}

	@Test
	void rejectsAParseThatFinishesAfterTheDetailDeadline() {
		UUID uuid = UUID.randomUUID();
		TimeTable page = timetable(uuid, "heute", "https://source/page.html");
		SubstitutionPlanService shortBudgetService = new SubstitutionPlanService(parser, persistence, 40);
		when(parser.parsePlanDocumentFromUrl(eq(page.getDetail()), anyInt())).thenAnswer(invocation -> {
			Thread.sleep(80);
			return parsed(plan("1", null));
		});

		IntegrationFailure failure = assertThrows(IntegrationFailure.class,
				() -> shortBudgetService.prepare(List.of(page)));

		assertEquals(IntegrationFailure.Code.SOURCE_UNAVAILABLE, failure.code());
	}

	@Test
	void rejectsUnsupportedDocumentAndEmptyDownload() {
		UUID uuid = UUID.randomUUID();
		TimeTable page = timetable(uuid, "heute", "https://source/page.html");
		when(parser.parsePlanDocumentFromUrl(page.getDetail(), 7_500))
				.thenReturn(new ParsedPlanDocument(new SubstitutionPlan(), "<html></html>",
						new PlanParseDiagnostics(PlanParseDiagnostics.Format.UNSUPPORTED,
								PlanParseDiagnostics.Status.UNSUPPORTED, List.of(), List.of(), 0, 0, 0, 0, 0, null,
								null)));

		assertEquals(IntegrationFailure.Code.INVALID_SOURCE_DATA,
				assertThrows(IntegrationFailure.class, () -> service.prepare(List.of(page))).code());
		assertEquals(IntegrationFailure.Code.INVALID_SOURCE_DATA,
				assertThrows(IntegrationFailure.class, () -> service.prepare(List.of())).code());
	}

	@Test
	void archiveStoresRawSourcePagesAfterPublication() {
		UUID uuid = UUID.randomUUID();
		TimeTable page = timetable(uuid, "heute", "https://source/page.html");
		ParsedPlanDocument document = parsed(plan("1", null));
		when(parser.parsePlanDocumentFromUrl(page.getDetail(), 7_500)).thenReturn(document);
		var prepared = service.prepare(List.of(page));

		service.archive(prepared);

		verify(persistence).store(page, document.getPlan(), document.getRawHtml());
	}

	@Test
	void archiveKeepsEachPagePlanIntactWhenPagesAreCombined() {
		UUID uuid = UUID.randomUUID();
		TimeTable pageOne = timetable(uuid, "heute", "https://source/page-1.html");
		TimeTable pageTwo = timetable(uuid, "heute", "https://source/page-2.html");
		ParsedPlanDocument first = parsed(plan("1", "announcement"));
		ParsedPlanDocument second = parsed(plan("2", "announcement"));
		when(parser.parsePlanDocumentFromUrl(pageOne.getDetail(), 7_500)).thenReturn(first);
		when(parser.parsePlanDocumentFromUrl(pageTwo.getDetail(), 7_500)).thenReturn(second);

		var prepared = service.prepare(List.of(pageOne, pageTwo));
		service.archive(prepared);

		assertEquals(List.of("1", "2"), prepared.plans().getFirst().getEntries().stream()
				.map(SubstitutionEntry::getPeriod).toList());
		assertEquals(List.of("1"),
				first.getPlan().getEntries().stream().map(SubstitutionEntry::getPeriod).toList());
		assertEquals(List.of("2"),
				second.getPlan().getEntries().stream().map(SubstitutionEntry::getPeriod).toList());
		verify(persistence).store(pageOne, first.getPlan(), first.getRawHtml());
		verify(persistence).store(pageTwo, second.getPlan(), second.getRawHtml());
	}

	private TimeTable timetable(UUID uuid, String group, String detail) {
		return new DSBMobile("", "").new TimeTable(uuid, group, "", "", detail);
	}

	private SubstitutionPlan plan(String period, String news) {
		SubstitutionPlan plan = new SubstitutionPlan("date", "title");
		SubstitutionEntry entry = new SubstitutionEntry();
		entry.setClasses("10a");
		entry.setPeriod(period);
		plan.addEntry(entry);
		if (news != null) {
			plan.getNews().addNewsItem(news);
		}
		return plan;
	}

	private ParsedPlanDocument parsed(SubstitutionPlan plan) {
		return new ParsedPlanDocument(plan, "<html>source</html>");
	}

	private PlanParseDiagnostics diagnostics(int page, int count) {
		return new PlanParseDiagnostics(PlanParseDiagnostics.Format.GROUPED, PlanParseDiagnostics.Status.VALID,
				List.of("stunde", "text"), List.of(), 2, 1, 1, 1, 0, page, count);
	}
}
