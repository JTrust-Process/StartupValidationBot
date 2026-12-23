package com.startupvalidationbot.radar.notify;

import org.springframework.stereotype.Service;

import com.startupvalidationbot.diligence.DiligenceDomain.PlatformCampaign;
import com.startupvalidationbot.diligence.DiligenceStore;
import com.startupvalidationbot.radar.RadarDomain.Company;
import com.startupvalidationbot.radar.RadarStore;
import com.startupvalidationbot.radar.notify.EmailIndustryFilter.Decision;

/** Gathers what the app already knows about a company and asks whether it belongs in email. */
@Service
public class EmailEligibilityService {
    private final RadarStore radar;
    private final DiligenceStore diligence;
    private final EmailIndustryFilter filter;

    public EmailEligibilityService(RadarStore radar, DiligenceStore diligence, EmailIndustryFilter filter) {
        this.radar = radar;
        this.diligence = diligence;
        this.filter = filter;
    }

    public Decision company(Company company) {
        return filter.classify(company, radar.latestAnalysis(company.id()).orElse(null), null);
    }

    public Decision offering(long companyId, long offeringId) {
        Company company = radar.findCompany(companyId)
                .orElseThrow(() -> new IllegalArgumentException("Radar company not found: " + companyId));
        String headline = diligence.findCampaign(offeringId).map(PlatformCampaign::headline).orElse(null);
        return filter.classify(company, radar.latestAnalysis(companyId).orElse(null), headline);
    }
}
