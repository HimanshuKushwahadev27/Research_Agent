package com.emi.research_agent.eval;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** Runs the evaluation suite on startup when the {@code eval} Spring profile is active. */
@Component
@Profile("eval")
@RequiredArgsConstructor
@Slf4j
public class EvalCommandLineRunner implements ApplicationRunner {
    private final EvaluationRunner evaluationRunner;
    private final EvalProperties evalProperties;
    private final ConfigurableApplicationContext applicationContext;

    @Override
    public void run(ApplicationArguments args) throws Exception {
        EvaluationRunner.EvalRunOutput output = evaluationRunner.runAll();
        var overall = output.report().summary().overall();
        log.info(
                "Evaluation complete ({} cases, {} matched expected outcome). Reports written to {}, {}, {}",
                overall.totalCases(),
                overall.outcomeMatches(),
                output.outputFiles().csv(),
                output.outputFiles().json(),
                output.outputFiles().markdown());
        if (evalProperties.exitOnComplete()) {
            SpringApplication.exit(applicationContext, () -> 0);
        }
    }
}
