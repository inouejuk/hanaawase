package jp.hanaawase.web.application;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;
import jp.hanaawase.persistence.GameModels.Game;
import jp.hanaawase.persistence.GameService;
import jp.hanaawase.persistence.GameSnapshot;
import jp.hanaawase.persistence.SqliteDatabase;
import jp.hanaawase.scoring.CardMaster;

import static jp.hanaawase.web.application.InputModels.*;
import static jp.hanaawase.web.application.UpdateRejectedException.Reason.*;

/** Temporary result of an edit or deletion. Only the synchronous post-commit callback may apply it. */
record RoundChange(boolean discard, BaseSnapshot next, Input continued) {
    static RoundChange prepare(Connection c, DraftView fresh, long gameId, boolean discard) throws SQLException {
        if (fresh == null || fresh.data().gameId() != gameId) return new RoundChange(false, null, null);
        if (discard) return new RoundChange(true, null, null);
        var old = fresh.data();
        var next = new BaseSnapshot(GameSnapshot.fingerprint(c, gameId));
        GameService.requireNewRoundTarget(c, gameId, old.roundNo(), old.totalRounds(), next.fingerprint());
        return new RoundChange(false, next, revalidate(SqliteDatabase.loadMaster(c), fresh));
    }

    static boolean unavailable(Game game, Input input) {
        for (int i = 0; i < 3; i++) {
            int seat = i + 1;
            long id = input.playersBySeat().get(i);
            if (!input.participantsConfirmed() && id == 0) continue;
            // Inactive existing members remain eligible in their original seat.
            if (game.participants().stream().noneMatch(p -> p.seatNo() == seat && p.playerId() == id))
                return true;
        }
        return false;
    }

    static void checkApproval(String expected, String approval) {
        if (!Objects.equals(expected, approval))
            throw new UpdateRejectedException(expected != null && approval == null ? APPROVAL_REQUIRED : STALE);
    }

    private static Input revalidate(CardMaster master, DraftView fresh) {
        var input = fresh.data().input();
        if (input.stage() != Stage.B_VALID && input.stage() != Stage.C_CONFIRMED) return input;
        CardSelection.complement(master, input);
        if (input.stage() == Stage.C_CONFIRMED && input.pendingACardIds() == null
                && input.pendingBCardIds() == null && !CardSelection.canOpen(input, "confirm", fresh.revision()))
            return new Input(input.playersBySeat(), input.aCardIds(), input.bCardIds(), null,
                    Stage.B_VALID, null, input.participantsConfirmed());
        return input;
    }
}
