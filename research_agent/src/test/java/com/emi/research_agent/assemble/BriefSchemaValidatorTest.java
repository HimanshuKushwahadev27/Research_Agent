package com.emi.research_agent.assemble;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class BriefSchemaValidatorTest {
    private BriefSchemaValidator validator;

    @BeforeEach
    void setUp() {
        validator = new BriefSchemaValidator(new ObjectMapper().findAndRegisterModules());
    }

    @Test
    void acceptsBriefWithAllFixedSectionsAndEvidenceOffsets() {
        assertThat(validator.validate(validBrief())).isEmpty();
    }

    @Test
    void rejectsBriefMissingARequiredSection() {
        var brief = validBrief();
        var missingSection = new Brief(
                brief.companyInput(),
                brief.resolvedEntity(),
                brief.status(),
                brief.limits(),
                brief.usage(),
                brief.sections().subList(1, brief.sections().size()));

        assertThat(validator.validate(missingSection)).isNotEmpty();
    }

    @Test
    void rejectsBriefWithSectionsOutOfOrder() {
        var brief = validBrief();
        var sections = brief.sections().stream().toList();
        var reorderedSections = new ArrayList<>(sections);
        Collections.swap(reorderedSections, 0, 1);
        var reorderedBrief = new Brief(
                brief.companyInput(),
                brief.resolvedEntity(),
                brief.status(),
                brief.limits(),
                brief.usage(),
                reorderedSections);

        assertThat(validator.validate(reorderedBrief)).isNotEmpty();
    }

    private static Brief validBrief() {
        var source = new Brief.Source(
                "https://example.com/about",
                "About Example",
                "Example",
                LocalDate.of(2026, 1, 1),
                Instant.parse("2026-12-06T09:00:00Z"),
                "Example was founded in 2020.",
                0,
                28);
        var claim = new Brief.Claim(
                "claim-1",
                "Example was founded in 2020.",
                List.of(source),
                new Brief.Verification(
                        Brief.VerificationStatus.PENDING,
                        Brief.VerificationMethod.NONE,
                        null),
                null);
        var sections = Arrays.stream(Brief.SectionKey.values())
                .map(key -> new Brief.Section(
                        key,
                        key == Brief.SectionKey.OVERVIEW
                                ? Brief.SectionStatus.FOUND
                                : Brief.SectionStatus.NOT_FOUND,
                        key == Brief.SectionKey.OVERVIEW ? List.of(claim) : List.of()))
                .toList();

        return new Brief(
                new Brief.CompanyInput("Example", "https://example.com", "US"),
                new Brief.ResolvedEntity("Example, Inc.", List.of("Example"), "example.com", "US", "Official domain match."),
                Brief.Status.COMPLETE,
                new Brief.Limits(10000, new BigDecimal("1.00"), 60),
                new Brief.Usage(10, 5, new BigDecimal("0.01"), 2.5, 1, 1, 0),
                sections);
    }
}
