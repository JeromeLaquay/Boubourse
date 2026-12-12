package fr.boubourse.api;

import fr.boubourse.api.ApiModels.DataRefreshSummary;
import fr.boubourse.api.ApiModels.DailyWorkflowResult;
import fr.boubourse.api.ApiModels.EvaluationSummary;
import fr.boubourse.api.ApiModels.EveningWorkflowResult;
import fr.boubourse.api.ApiModels.MarketDashboard;
import fr.boubourse.api.ApiModels.MorningWorkflowResult;
import fr.boubourse.api.ApiModels.ScoreRow;
import fr.boubourse.service.DailyMarketWorkflow;
import fr.boubourse.service.MarketCommandService;
import fr.boubourse.service.MarketDates;
import fr.boubourse.service.MarketQueryService;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.List;

@RestController
@RequestMapping("/api")
public class BoubourseController {
    private final MarketCommandService commands;
    private final MarketQueryService queries;
    private final DailyMarketWorkflow daily;

    public BoubourseController(MarketCommandService commands, MarketQueryService queries, DailyMarketWorkflow daily) {
        this.commands = commands;
        this.queries = queries;
        this.daily = daily;
    }

    @GetMapping("/dashboard")
    public MarketDashboard dashboard() {
        return queries.dashboard();
    }

    @GetMapping("/scores")
    public List<ScoreRow> scores(@RequestParam(required = false) LocalDate date) {
        return queries.scores(date == null ? MarketDates.currentTargetDate() : date);
    }

    @GetMapping("/metrics")
    public EvaluationSummary metrics(@RequestParam(required = false) String symbol) {
        return queries.metrics(symbol);
    }

    @GetMapping("/history/{symbol}")
    public ApiModels.AssetHistory history(@PathVariable String symbol) {
        return queries.history(symbol);
    }

    @PostMapping("/data/refresh")
    public DataRefreshSummary refresh(@RequestParam(required = false) LocalDate from,
                                     @RequestParam(required = false) LocalDate through) {
        LocalDate latest = MarketDates.latestCompletedSessionDate();
        LocalDate throughDate = through == null ? latest : through;
        if (throughDate.isAfter(latest)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "La date de fin doit être une séance terminée.");
        }
        if (from != null && from.isAfter(throughDate)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "La date de début doit précéder ou égaler la date de fin.");
        }
        return commands.refreshAll(from, throughDate);
    }

    @PostMapping("/workflow/daily")
    public DailyWorkflowResult daily() {
        return daily.run();
    }

    @PostMapping("/scores/evening")
    public int eveningScore(@RequestParam("date") LocalDate targetDate) {
        return commands.generateEveningScores(targetDate);
    }

    @PostMapping("/workflow/evening")
    public EveningWorkflowResult evening(@RequestParam(required = false) LocalDate date) {
        return commands.eveningWorkflow(date == null ? MarketDates.today() : date);
    }

    @PostMapping("/workflow/morning")
    public MorningWorkflowResult morning(@RequestParam(required = false) LocalDate date) {
        return commands.generateMorningScores(date == null ? MarketDates.today() : date);
    }

    @PostMapping("/scores/realized")
    public int realize(@RequestParam(required = false) LocalDate date) {
        return commands.realize(date == null ? MarketDates.today() : date);
    }
}
