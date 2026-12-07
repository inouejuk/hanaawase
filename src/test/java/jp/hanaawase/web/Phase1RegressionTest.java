package jp.hanaawase.web;

import java.nio.file.Path;
import jp.hanaawase.persistence.PersistenceVerification;
import jp.hanaawase.scoring.ScoringContractVerification;
import jp.hanaawase.scoring.ScoringVerification;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Runs every existing verification under Maven without changing their fixtures or assertions. */
class Phase1RegressionTest {
    private static final Path ROOT = Path.of("").toAbsolutePath();
    private static Path workspace;

    @BeforeAll
    static void prepare() throws Exception {
        workspace = Phase1Fixtures.workspace("Phase1RegressionTest");
    }

    @Test
    void fixedScoringFixtures() throws Exception {
        Path tsv = Phase1Fixtures.scoringTsv(ROOT, workspace.resolve("scoring-fixtures.tsv"));
        ScoringVerification.main(new String[]{ROOT.resolve("hanafuda_cards.csv").toString(), tsv.toString()});
    }

    @Test
    void scoringContract() throws Exception {
        ScoringContractVerification.main(new String[]{ROOT.resolve("hanafuda_cards.csv").toString(),
                workspace.resolve("contract").toString()});
    }

    @Test
    void persistenceAndCli() throws Exception {
        PersistenceVerification.main(new String[]{ROOT.toString(), workspace.toString()});
    }
}
