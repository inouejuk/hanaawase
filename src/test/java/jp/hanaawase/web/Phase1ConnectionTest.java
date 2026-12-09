package jp.hanaawase.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import jp.hanaawase.Main;
import jp.hanaawase.io.CsvCardMasterReader;
import jp.hanaawase.io.RoundJsonReader;
import jp.hanaawase.persistence.GameModels.Summary;
import jp.hanaawase.persistence.GameService;
import jp.hanaawase.persistence.SqliteDatabase;
import jp.hanaawase.rules.DealerRotation;
import jp.hanaawase.scoring.CardMaster;
import jp.hanaawase.scoring.RoundCalculator;
import jp.hanaawase.scoring.ScoreModels.*;
import jp.hanaawase.scoring.Yaku;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Calls the same Phase1 classes through Spring; publishes no test or business URLs. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        classes = {WebApplication.class, Phase1ConnectionTest.CreationProbe.class})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class Phase1ConnectionTest {
    private static final Path ROOT = Path.of("").toAbsolutePath();
    private static final Path WORK = workspace();
    private static final AtomicInteger CREATED = new AtomicInteger();
    private static final RoundContext CONTEXT = new RoundContext(100, 12, Map.of(17L, 1, 18L, 2, 19L, 3));
    @Autowired ObjectProvider<RoundCalculator> calculators;
    @Autowired ObjectProvider<GameService> games;
    @Autowired ApplicationContext context;
    @LocalServerPort int port;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("hanaawase.database-path", () -> WORK.resolve("never-created.db").toString());
    }

    @BeforeAll
    void noEagerDbOrMasterCreation() {
        assertThat(CREATED.get()).isZero();
        assertThat(context.isPrototype("roundCalculator")).isTrue();
        assertThat(context.isPrototype("gameService")).isTrue();
        assertThat(Files.exists(WORK.resolve("never-created.db"))).isFalse();
        assertThat(Files.exists(Path.of(System.getProperty("user.home"), ".hanaawase"))).isFalse();
    }

    @Test
    void fixedQAndAllSeatVectorsUseTheExistingCalculator() throws Exception {
        CardMaster master = CsvCardMasterReader.read(ROOT.resolve("hanafuda_cards.csv"));
        var calculator = calculators.getObject(master);
        assertThat(calculator.getClass()).isEqualTo(RoundCalculator.class);
        var q = RoundJsonReader.read(ROOT.resolve("samples/rounds/baseline.json"));
        assertMonthlyEvenFixture(q);
        var result = calculator.calculate(q, CONTEXT);
        assertVector(result, List.of(88, 83, 93), List.of(90, 0, 40), List.of(140, -135, -5));
        assertThat(result).isEqualTo(new RoundCalculator(master).calculate(q, CONTEXT));
        for (int owner = 0; owner < 3; owner++) {
            var groups = List.of(new ArrayList<Integer>(), new ArrayList<Integer>(), new ArrayList<Integer>());
            groups.get(owner).addAll(IntStream.rangeClosed(1, 48).boxed().toList());
            RoundInput input = input(100, 1, List.of(17L, 18L, 19L), groups);
            assertMonthlyEvenFixture(input);
            var actual = calculator.calculate(input, CONTEXT);
            List<Integer> cards = new ArrayList<>(List.of(0, 0, 0)); cards.set(owner, 264);
            List<Integer> roles = new ArrayList<>(List.of(0, 0, 0)); roles.set(owner, 470);
            List<Integer> scores = new ArrayList<>(List.of(-558, -558, -558)); scores.set(owner, 1116);
            assertVector(actual, cards, roles, scores);
            var winner = actual.results().get(owner);
            assertThat(winner.establishedYaku()).containsExactly(Yaku.values());
            assertThat(winner.appliedYaku()).hasSize(11);
            assertThat(winner.yakuResults().stream().filter(y -> !y.applied()).map(y -> y.yaku()).toList())
                    .containsExactlyInAnyOrder(Yaku.SHIKO, Yaku.OMOTE_SUGAWARA, Yaku.ROKUTAN, Yaku.HANAMI, Yaku.TSUKIMI);
            assertThat(actual).isEqualTo(new RoundCalculator(master).calculate(input, CONTEXT));
        }
        System.out.println("A-Q/ALL: Q and ALL-A/B/C fixed vectors passed; monthly-even calculation inputs only, no Web workflow.");
    }

    @Test
    void cliAndSpringServiceAgreeOnAnExplicitDedicatedDatabase() throws Exception {
        Path db = WORK.resolve("cli-spring.db");
        SqliteDatabase.initialize(db, ROOT); // Existing Phase1 test setup, not Web lifecycle.
        var service = games.getObject(db);
        assertThat(service.getClass()).isEqualTo(GameService.class);
        List<Long> ids = List.of(service.registerPlayer("A").playerId(), service.registerPlayer("B").playerId(),
                service.registerPlayer("C").playerId());
        long gameId = service.startGame(3, ids).gameId();
        var source = RoundJsonReader.read(ROOT.resolve("samples/rounds/baseline.json"));
        var groups = source.capturedCards().stream().map(PlayerCards::cardIds).toList();
        var q = input(gameId, 1, ids, groups);
        var master = new SqliteDatabase(db).transaction(false, SqliteDatabase::loadMaster);
        var expected = calculators.getObject(master).calculate(q,
                new RoundContext(gameId, 3, Map.of(ids.get(0), 1, ids.get(1), 2, ids.get(2), 3)));
        Path json = WORK.resolve("cli-q.json"); new ObjectMapper().writeValue(json.toFile(), q);
        var cli = (Summary) Main.execute(new String[]{db.toString(), "round-save", json.toString()});
        assertThat(cli.rounds().getFirst().results().stream().map(p -> p.score()).toList()).isEqualTo(expected.results());
        assertThat(service.summary(gameId, null)).isEqualTo(cli);
        assertThat(service.personalStats(ids.get(0)).totalScore()).isEqualTo(140);
        assertThat(service.personalStats(ids.get(1)).averageScore()).isEqualTo(-135.0);
        assertThat(cli.standings().stream().map(s -> s.rank()).toList()).isEqualTo(List.of(1, 3, 2));
        assertThat(cli.rounds().getFirst().dealer().seatNo()).isEqualTo(1);
        assertThat(IntStream.rangeClosed(1, 12).map(DealerRotation::seatNo).boxed().toList())
                .containsExactly(1, 2, 3, 1, 2, 3, 1, 2, 3, 1, 2, 3);
        byte[] beforeReopen = Files.readAllBytes(db);
        assertThat(games.getObject(db).summary(gameId, null)).isEqualTo(cli);
        assertThat(Files.readAllBytes(db)).isEqualTo(beforeReopen);
        Path absent = WORK.resolve("missing-explicit.db");
        assertThatThrownBy(() -> games.getObject(absent)).hasRootCauseInstanceOf(IllegalArgumentException.class);
        assertThat(Files.exists(absent)).isFalse();
        System.out.println("A-CLI/SPRING: identical Q scores, summaries, ranks, averages, dealer and read-only reopen passed.");
    }

    @Test
    void startupRemainsUnpreparedAndBusinessEndpointsStayClosed() throws Exception {
        var client = HttpClient.newHttpClient();
        var startup = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/startup")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(startup.statusCode()).isEqualTo(200);
        assertThat(startup.body()).contains("data-startup-state=").doesNotContain("READY");
        var update = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/games"))
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(update.statusCode()).isEqualTo(403);
        assertThat(Files.exists(WORK.resolve("never-created.db"))).isFalse();
        assertThat(Files.exists(Path.of(System.getProperty("user.home"), ".hanaawase"))).isFalse();
    }

    static RoundInput input(long gameId, int roundNo, List<Long> ids, List<? extends List<Integer>> groups) {
        return new RoundInput(gameId, roundNo, IntStream.range(0, 3)
                .mapToObj(i -> new PlayerCards(ids.get(i), groups.get(i))).toList());
    }

    /** Fixture assertion only; intentionally not an implementation of Web input validation. */
    static void assertMonthlyEvenFixture(RoundInput input) {
        for (PlayerCards player : input.capturedCards()) for (int month = 1; month <= 12; month++) {
            int selectedMonth = month;
            assertThat(player.cardIds().stream().filter(id -> (id - 1) / 4 + 1 == selectedMonth).count())
                    .isIn(0L, 2L, 4L);
        }
    }

    private static void assertVector(RoundResult result, List<Integer> cards, List<Integer> roles, List<Integer> scores) {
        assertThat(result.results().stream().map(PlayerScore::cardPoints).toList()).isEqualTo(cards);
        assertThat(result.results().stream().map(PlayerScore::yakuPoints).toList()).isEqualTo(roles);
        assertThat(result.results().stream().map(PlayerScore::roundScore).toList()).isEqualTo(scores);
        assertThat(result.results().stream().mapToInt(PlayerScore::roundScore).sum()).isZero();
    }

    private static Path workspace() {
        try { return Phase1Fixtures.workspace("Phase1ConnectionTest"); }
        catch (Exception failure) { throw new ExceptionInInitializerError(failure); }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class CreationProbe {
        @Bean
        static BeanPostProcessor countPhase1Instances() {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String name) {
                    if (bean instanceof RoundCalculator || bean instanceof GameService) CREATED.incrementAndGet();
                    return bean;
                }
            };
        }
    }
}
