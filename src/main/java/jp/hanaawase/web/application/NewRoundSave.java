package jp.hanaawase.web.application;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ConcurrentModificationException;
import jp.hanaawase.persistence.GameModels.Summary;
import jp.hanaawase.persistence.GameService;

import static jp.hanaawase.web.application.InputModels.*;
import static jp.hanaawase.web.application.UpdateRejectedException.Reason.*;

/** Database work only. Admission must resolve the owner's current draft before advancing its revision. */
final class NewRoundSave {
    private NewRoundSave() { }

    static Summary save(Connection connection, DraftView draft) throws SQLException {
        if (draft.mode() != Mode.NEW) throw new UpdateRejectedException(STALE);
        var seed = draft.data();
        try {
            return GameService.saveNewRound(connection, seed.gameId(), seed.roundNo(), seed.totalRounds(),
                    seed.baseSnapshot().fingerprint(), (game, master) -> {
                        if (CardInputService.assigned(game.participants(), seed.input().playersBySeat()).size() != 3)
                            throw new UpdateRejectedException(PARTICIPANTS_REQUIRED);
                        return CardSelection.confirmedRound(master, draft);
                    });
        } catch (ConcurrentModificationException conflict) {
            throw new UpdateRejectedException(STALE);
        }
    }
}
