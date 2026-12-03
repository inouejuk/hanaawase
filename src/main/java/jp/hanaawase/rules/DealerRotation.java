package jp.hanaawase.rules;

/** Every round's dealer seat is fixed from the outset: A, B, C, A, ... .
 * Scores, people and saved/missing rounds never change that assignment.
 */
public final class DealerRotation {
    private DealerRotation() { }

    public static int seatNo(int roundNo) {
        if (roundNo < 1) throw new IllegalArgumentException("roundNo must be positive");
        return ((roundNo - 1) % 3) + 1;
    }
}
