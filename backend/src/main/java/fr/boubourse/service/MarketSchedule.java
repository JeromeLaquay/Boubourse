package fr.boubourse.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class MarketSchedule {
    private static final Logger log = LoggerFactory.getLogger(MarketSchedule.class);
    private final DailyMarketWorkflow daily;

    public MarketSchedule(DailyMarketWorkflow daily) {
        this.daily = daily;
    }

    @Scheduled(cron = "${boubourse.market-data.daily-cron:0 0 8 * * *}", zone = "Europe/Paris")
    public void morningWorkflow() {
        var result = daily.run();
        log.info("Collecte jusqu’au {} : {}/{} actifs importés, {} évalués. Prévisions {} : {} créées, "
                        + "{} déjà présentes, {} sans clôture, {} erreurs ({}).",
                result.closedThrough(), result.refresh().completed(), result.refresh().requested(), result.evaluated(),
                result.targetSessionDate(), result.predicted(), result.alreadyPredicted(), result.missingPrices(),
                result.failed(), result.forecastStatus());
        if (result.refresh().stoppedEarly()) {
            log.warn("Collecte Marketstack interrompue : {}", result.refresh().stopReason());
        }
    }
}
