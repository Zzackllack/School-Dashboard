package com.schooldashboard.service;

import com.schooldashboard.integration.IntegrationSources.DsbCredentials;
import com.schooldashboard.util.DSBMobile.TimeTable;
import java.util.List;

public interface DsbClient {
	List<TimeTable> getTimeTables();

	List<TimeTable> fetchTimeTables(DsbCredentials credentials);

	Object getNews();
}
