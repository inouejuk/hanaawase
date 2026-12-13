package jp.hanaawase.web.application;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Immutable input contracts. No DB loading, monthly validation, scoring, or persistence. */
public final class InputModels {
    private InputModels() { }

    public enum Mode { NEW, EDIT }
    public enum Stage { NEW, A_VALID, B_VALID, C_CONFIRMED }
    public enum Screen { S01, S02, S06, S07, S08, S09, S10, S11, S12, S13 }
    public enum Subject { SETUP, GAME, ROUND, PLAYER }

    public record Target(Subject subject, String id) {
        public Target {
            Objects.requireNonNull(subject);
            Objects.requireNonNull(id);
            switch (subject) {
                case SETUP -> {
                    if (!UUID.fromString(id).toString().equals(id)) throw new IllegalArgumentException("Invalid setup ID");
                }
                case GAME, PLAYER -> {
                    long value = Long.parseLong(id);
                    positive(value);
                    if (!Long.toString(value).equals(id)) throw new IllegalArgumentException("Invalid target ID");
                }
                case ROUND -> {
                    String[] parts = id.split(":", -1);
                    if (parts.length != 2) throw new IllegalArgumentException("Invalid round target");
                    long game = Long.parseLong(parts[0]);
                    int round = Integer.parseInt(parts[1]);
                    positive(game);
                    if (round < 1 || round > 12 || !(game + ":" + round).equals(id)) {
                        throw new IllegalArgumentException("Invalid round target");
                    }
                }
            }
        }
        public static Target setup(UUID id) { return new Target(Subject.SETUP, id.toString()); }
        public static Target game(long id) { positive(id); return new Target(Subject.GAME, Long.toString(id)); }
        public static Target player(long id) { positive(id); return new Target(Subject.PLAYER, Long.toString(id)); }
        public static Target round(long game, int round) {
            positive(game);
            if (round < 1 || round > 12) throw new IllegalArgumentException("Invalid round number");
            return new Target(Subject.ROUND, game + ":" + round);
        }
    }

    public enum Action {
        UPDATE_INPUT(false), DISCARD_NEW(false), CANCEL_EDIT(false), SWITCH_NEW(false),
        START_EDIT(false), END_SESSION(false),
        REGISTER_PLAYER(true), RENAME_PLAYER(true), DEACTIVATE_PLAYER(true), START_GAME(true),
        RESUME_GAME(false), NEXT_ROUND(false), SAVE_NEW(true), SAVE_EDIT(true),
        DELETE_ROUND(true), SUBSTITUTE(true);

        private final boolean tokenRequired;
        Action(boolean tokenRequired) { this.tokenRequired = tokenRequired; }
        public boolean tokenRequired() { return tokenRequired; }
    }

    public record BaseSnapshot(String fingerprint) {
        public BaseSnapshot {
            if (fingerprint == null || !fingerprint.matches("[0-9a-fA-F]{64}")) {
                throw new IllegalArgumentException("SHA-256 base fingerprint required");
            }
        }
    }

    /** Only server-selected screens; never an arbitrary URL or redirect parameter. */
    public record ReturnContext(Screen screen, UUID originDraftId, Long gameId, Integer roundNo, int scrollY) {
        public ReturnContext {
            Objects.requireNonNull(screen);
            if (gameId != null) positive(gameId);
            if (roundNo != null && (roundNo < 1 || roundNo > 12)) throw new IllegalArgumentException("Invalid round");
            if (scrollY < 0) throw new IllegalArgumentException("Invalid scroll position");
        }
    }

    /** Preserve order, duplicate IDs, and odd pending selections for subsequent validation. */
    public record Input(List<Long> playersBySeat, List<Integer> aCardIds, List<Integer> bCardIds,
            List<Integer> pendingACardIds, List<Integer> pendingBCardIds,
            Stage stage, Long confirmedRevision, boolean participantsConfirmed, String pendingAError) {
        public Input(List<Long> playersBySeat, List<Integer> aCardIds, List<Integer> bCardIds,
                List<Integer> pendingACardIds, List<Integer> pendingBCardIds,
                Stage stage, Long confirmedRevision, boolean participantsConfirmed) {
            this(playersBySeat, aCardIds, bCardIds, pendingACardIds, pendingBCardIds,
                    stage, confirmedRevision, participantsConfirmed, null);
        }

        public Input(List<Long> playersBySeat, List<Integer> aCardIds, List<Integer> bCardIds,
                List<Integer> pendingACardIds, Stage stage, Long confirmedRevision, boolean participantsConfirmed) {
            this(playersBySeat, aCardIds, bCardIds, pendingACardIds, null, stage, confirmedRevision, participantsConfirmed);
        }

        public Input {
            playersBySeat = List.copyOf(playersBySeat);
            if (playersBySeat.size() != 3) throw new IllegalArgumentException("Three seats required");
            aCardIds = cards(aCardIds);
            bCardIds = cards(bCardIds);
            pendingACardIds = pendingACardIds == null ? null : cards(pendingACardIds);
            pendingBCardIds = pendingBCardIds == null ? null : cards(pendingBCardIds);
            if (pendingAError != null && pendingACardIds == null) throw new IllegalArgumentException("Missing pending A");
            Objects.requireNonNull(stage);
        }
    }

    public record DraftSeed(long gameId, int roundNo, int totalRounds, Input input,
            BaseSnapshot baseSnapshot, ReturnContext returnContext) {
        public DraftSeed {
            positive(gameId);
            rounds(totalRounds);
            if (roundNo < 1 || roundNo > totalRounds) throw new IllegalArgumentException("Invalid round number");
            Objects.requireNonNull(input);
            Objects.requireNonNull(baseSnapshot);
            Objects.requireNonNull(returnContext);
        }
        public Target target() { return Target.round(gameId, roundNo); }
    }

    public record DraftRef(UUID id, long revision) { }
    public record Origin(DraftRef draft, BaseSnapshot baseSnapshot) { }
    public record DraftView(UUID id, Mode mode, long revision, DraftSeed data, Origin origin) { }

    public record GameSetupInput(List<Long> selectedPlayerIds, int totalRounds) {
        public GameSetupInput {
            selectedPlayerIds = List.copyOf(selectedPlayerIds);
            if (selectedPlayerIds.size() > 3) throw new IllegalArgumentException("At most three selections");
            rounds(totalRounds);
        }
    }

    public record GameSetupState(UUID setupId, long revision, GameSetupInput input) { }

    private static List<Integer> cards(List<Integer> ids) {
        if (ids.size() > 48) throw new IllegalArgumentException("At most 48 cards");
        return List.copyOf(ids);
    }
    private static void positive(long id) { if (id <= 0) throw new IllegalArgumentException("Positive ID required"); }
    private static void rounds(int value) {
        if (value != 3 && value != 6 && value != 9 && value != 12) throw new IllegalArgumentException("Invalid total rounds");
    }
}
