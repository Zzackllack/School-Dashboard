package com.schooldashboard.service;

import com.schooldashboard.integration.IntegrationFailure;
import com.schooldashboard.integration.IntegrationFailure.Code;
import com.schooldashboard.model.ParsedPlanDocument;
import com.schooldashboard.model.PlanParseDiagnostics;
import com.schooldashboard.model.SubstitutionEntry;
import com.schooldashboard.model.SubstitutionPlan;
import com.schooldashboard.util.DSBMobile.TimeTable;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class SubstitutionPlanService {

	private static final Logger logger = LoggerFactory.getLogger(SubstitutionPlanService.class);
	private static final Pattern PAGE_IN_NAME_PATTERN = Pattern.compile("(?i)(?:seite|page)[-_ ]*(\\d+)");
	private static final Pattern TRAILING_PAGE_PATTERN = Pattern.compile("(\\d+)(?=\\.html?(?:$|[?#]))");

	private static final int MAX_DOCUMENTS = 32;
	private static final int DETAIL_BUDGET_MS = 20_000;

	private final SubstitutionPlanParserService parserService;
	private final SubstitutionPlanPersistenceService persistenceService;
	private final int detailBudgetMs;

	@Autowired
	public SubstitutionPlanService(SubstitutionPlanParserService parserService,
			SubstitutionPlanPersistenceService persistenceService) {
		this(parserService, persistenceService, DETAIL_BUDGET_MS);
	}

	SubstitutionPlanService(SubstitutionPlanParserService parserService,
			SubstitutionPlanPersistenceService persistenceService, int detailBudgetMs) {
		this.parserService = parserService;
		this.persistenceService = persistenceService;
		this.detailBudgetMs = detailBudgetMs;
	}

	/**
	 * Validates the whole download before any published plans or settings can
	 * change.
	 */
	public PreparedPlans prepare(List<TimeTable> timeTables) {
		if (timeTables == null || timeTables.isEmpty() || timeTables.size() > MAX_DOCUMENTS) {
			throw new IntegrationFailure(Code.INVALID_SOURCE_DATA);
		}
		long deadline = System.nanoTime() + Duration.ofMillis(detailBudgetMs).toNanos();
		Map<UUID, List<TimeTable>> grouped = groupTimetables(timeTables);
		List<SubstitutionPlan> plans = new ArrayList<>();
		List<ParsedPage> pages = new ArrayList<>();
		for (Map.Entry<UUID, List<TimeTable>> group : sortedGroups(grouped)) {
			plans.add(parseGroup(group.getValue(), pages, deadline));
		}
		plans.sort(Comparator.comparingInt(SubstitutionPlan::getSortPriority)
				.thenComparing(plan -> plan.getDate() == null ? "" : plan.getDate()));
		return new PreparedPlans(List.copyOf(plans), List.copyOf(pages));
	}

	public void archive(PreparedPlans prepared) {
		for (ParsedPage page : prepared.pages) {
			try {
				persistenceService.store(page.table(), page.document().getPlan(), page.document().getRawHtml());
			} catch (RuntimeException ex) {
				// Forensic history is outside the publication transaction.
				logger.warn("Could not archive a published substitution page ({})", ex.getClass().getSimpleName());
			}
		}
	}

	private Map<UUID, List<TimeTable>> groupTimetables(List<TimeTable> timeTables) {
		Map<UUID, List<TimeTable>> grouped = new HashMap<>();
		for (TimeTable table : timeTables == null ? List.<TimeTable>of() : timeTables) {
			if (table == null || table.getUUID() == null || table.getDetail() == null || table.getDetail().isBlank()) {
				throw new IntegrationFailure(Code.INVALID_SOURCE_DATA);
			}
			grouped.computeIfAbsent(table.getUUID(), ignored -> new ArrayList<>()).add(table);
		}
		return grouped;
	}

	private List<Map.Entry<UUID, List<TimeTable>>> sortedGroups(Map<UUID, List<TimeTable>> groups) {
		return groups.entrySet().stream()
				.sorted(Comparator
						.comparing((Map.Entry<UUID, List<TimeTable>> entry) -> groupPriority(entry.getValue()))
						.thenComparing(entry -> entry.getKey().toString()))
				.toList();
	}

	private int groupPriority(List<TimeTable> tables) {
		String groupName = tables.isEmpty() ? "" : tables.get(0).getGroupName();
		String lowerGroupName = groupName == null ? "" : groupName.toLowerCase(Locale.ROOT);
		return lowerGroupName.contains("heute") ? 1 : lowerGroupName.contains("morgen") ? 2 : 3;
	}

	private SubstitutionPlan parseGroup(List<TimeTable> unsortedTables, List<ParsedPage> allPages, long deadline) {
		List<TimeTable> tables = unsortedTables.stream()
				.sorted(Comparator.comparing(this::pageNumber, Comparator.nullsLast(Comparator.naturalOrder()))
						.thenComparing(table -> safePageLabel(table.getDetail())))
				.toList();
		List<ParsedPage> pages = new ArrayList<>();

		for (TimeTable table : tables) {
			long remainingMillis = Duration.ofNanos(deadline - System.nanoTime()).toMillis();
			if (remainingMillis <= 0) {
				throw new IntegrationFailure(Code.SOURCE_UNAVAILABLE);
			}
			ParsedPlanDocument document;
			try {
				document = parserService.parsePlanDocumentFromUrl(table.getDetail(),
						(int) Math.min(7_500, remainingMillis));
			} catch (RuntimeException ex) {
				throw new IntegrationFailure(Code.SOURCE_UNAVAILABLE);
			}
			ensureBeforeDeadline(deadline);
			if (document == null || document.getPlan() == null || document.getDiagnostics() == null
					|| !isSemanticallyPublishable(document)) {
				throw new IntegrationFailure(Code.INVALID_SOURCE_DATA);
			}
			pages.add(new ParsedPage(table, document));
		}

		if (!hasCompletePageSet(pages)) {
			throw new IntegrationFailure(Code.INVALID_SOURCE_DATA);
		}
		ensureBeforeDeadline(deadline);

		// Build a separate plan: each document's plan is archived later, so mutating
		// the first page here would store every page's entries under page 1's HTML.
		SubstitutionPlan firstPlan = pages.getFirst().document().getPlan();
		SubstitutionPlan combinedPlan = new SubstitutionPlan(firstPlan.getDate(), firstPlan.getTitle());
		combinedPlan.getNews().setDate(firstPlan.getNews().getDate());
		combinedPlan.getNews().getNewsItems().addAll(firstPlan.getNews().getNewsItems());
		for (ParsedPage page : pages) {
			combinedPlan.getEntries().addAll(page.document().getPlan().getEntries());
		}
		for (int i = 1; i < pages.size(); i++) {
			for (String newsItem : pages.get(i).document().getPlan().getNews().getNewsItems()) {
				if (!combinedPlan.getNews().getNewsItems().contains(newsItem)) {
					combinedPlan.getNews().addNewsItem(newsItem);
				}
			}
		}
		combinedPlan.setSortPriority(groupPriority(tables));
		ensureBeforeDeadline(deadline);
		allPages.addAll(pages);
		return combinedPlan;
	}

	private void ensureBeforeDeadline(long deadline) {
		if (System.nanoTime() >= deadline) {
			throw new IntegrationFailure(Code.SOURCE_UNAVAILABLE);
		}
	}

	private boolean hasCompletePageSet(List<ParsedPage> pages) {
		if (pages.isEmpty()) {
			return false;
		}
		Integer expectedPageCount = null;
		List<Integer> pageNumbers = new ArrayList<>();
		for (ParsedPage page : pages) {
			PlanParseDiagnostics diagnostics = page.document().getDiagnostics();
			if (diagnostics.getPageCount() != null || diagnostics.getPageNumber() != null) {
				if (diagnostics.getPageCount() == null || diagnostics.getPageNumber() == null) {
					return false;
				}
				if (expectedPageCount == null) {
					expectedPageCount = diagnostics.getPageCount();
				} else if (!expectedPageCount.equals(diagnostics.getPageCount())) {
					return false;
				}
				pageNumbers.add(diagnostics.getPageNumber());
			}
		}
		if (expectedPageCount == null) {
			return true;
		}
		if (pages.size() != expectedPageCount || pageNumbers.size() != expectedPageCount) {
			return false;
		}
		pageNumbers.sort(Comparator.naturalOrder());
		for (int i = 0; i < pageNumbers.size(); i++) {
			if (pageNumbers.get(i) != i + 1) {
				return false;
			}
		}
		return true;
	}

	private boolean isSemanticallyPublishable(ParsedPlanDocument parsedDocument) {
		PlanParseDiagnostics diagnostics = parsedDocument.getDiagnostics();
		SubstitutionPlan plan = parsedDocument.getPlan();
		if (!diagnostics.isPublishable() || plan.getEntries() == null) {
			return false;
		}
		if (diagnostics.getStatus() == PlanParseDiagnostics.Status.EMPTY) {
			return plan.getEntries().isEmpty();
		}
		return !plan.getEntries().isEmpty() && plan.getEntries().stream().allMatch(this::isMeaningfulEntry)
				&& (diagnostics.getValidEntries() == 0 || diagnostics.getValidEntries() == plan.getEntries().size());
	}

	private boolean isMeaningfulEntry(SubstitutionEntry entry) {
		if (entry == null || !hasVisibleValue(entry.getClasses())) {
			return false;
		}
		return Stream
				.of(entry.getPeriod(), entry.getAbsent(), entry.getSubstitute(), entry.getOriginalSubject(),
						entry.getSubject(), entry.getNewRoom(), entry.getType(), entry.getComment())
				.anyMatch(this::hasVisibleValue);
	}

	private boolean hasVisibleValue(String value) {
		return value != null && !value.isBlank() && !value.trim().equals("---");
	}

	private Integer pageNumber(TimeTable table) {
		String detail = table == null ? null : table.getDetail();
		if (detail == null) {
			return null;
		}
		String fileName = safePageLabel(detail);
		Matcher named = PAGE_IN_NAME_PATTERN.matcher(fileName);
		if (named.find()) {
			return parseInt(named.group(1));
		}
		Matcher trailing = TRAILING_PAGE_PATTERN.matcher(fileName);
		return trailing.find() ? parseInt(trailing.group(1)) : null;
	}

	private String safePageLabel(String detailUrl) {
		if (detailUrl == null || detailUrl.isBlank()) {
			return "unknown-" + shortHash("");
		}
		try {
			String path = URI.create(detailUrl).getPath();
			if (path != null && !path.isBlank()) {
				int slash = path.lastIndexOf('/');
				return path.substring(slash + 1).isBlank() ? "page-" + shortHash(detailUrl) : path.substring(slash + 1);
			}
		} catch (IllegalArgumentException ignored) {
			// Fall through to a non-reversible label for malformed test URLs.
		}
		return "page-" + shortHash(detailUrl);
	}

	private String shortHash(String value) {
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
			StringBuilder result = new StringBuilder(12);
			for (int i = 0; i < 6; i++) {
				result.append(String.format("%02x", digest[i]));
			}
			return result.toString();
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException("SHA-256 algorithm is not available", e);
		}
	}

	private Integer parseInt(String value) {
		try {
			return Integer.valueOf(value);
		} catch (NumberFormatException e) {
			return null;
		}
	}

	private record ParsedPage(TimeTable table, ParsedPlanDocument document) {
	}

	public static final class PreparedPlans {
		private final List<SubstitutionPlan> plans;
		private final List<ParsedPage> pages;

		private PreparedPlans(List<SubstitutionPlan> plans, List<ParsedPage> pages) {
			this.plans = plans;
			this.pages = pages;
		}

		public List<SubstitutionPlan> plans() {
			return plans;
		}
	}
}
