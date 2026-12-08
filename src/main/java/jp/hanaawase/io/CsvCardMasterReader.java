package jp.hanaawase.io;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import jp.hanaawase.scoring.Card;
import jp.hanaawase.scoring.CardMaster;
import jp.hanaawase.scoring.CardType;

/** Reader for the repository's six-column, unquoted UTF-8 master CSV. */
public final class CsvCardMasterReader {
    private CsvCardMasterReader() { }

    public static CardMaster read(Path path) throws IOException {
        return readLines(Files.readAllLines(path, StandardCharsets.UTF_8));
    }

    /** Classpath input for packaged initialization, using the same master parser. */
    public static CardMaster read(java.io.InputStream input) throws IOException {
        try (var reader = new java.io.BufferedReader(new java.io.InputStreamReader(input, StandardCharsets.UTF_8))) {
            return readLines(reader.lines().toList());
        }
    }

    private static CardMaster readLines(List<String> lines) {
        if (lines.isEmpty() || !lines.getFirst().replaceFirst("^\uFEFF", "")
                .equals("card_id,month,name,card_type,points,image_path")) {
            throw new IllegalArgumentException("Unexpected card master CSV header");
        }
        List<Card> cards = new ArrayList<>();
        for (int i = 1; i < lines.size(); i++) {
            String[] fields = lines.get(i).split(",", -1);
            if (fields.length != 6 || lines.get(i).contains("\"")) {
                throw new IllegalArgumentException("Invalid master CSV at line " + (i + 1));
            }
            try {
                cards.add(new Card(Integer.parseInt(fields[0]), Integer.parseInt(fields[1]), fields[2],
                        CardType.fromLabel(fields[3]), Integer.parseInt(fields[4]), fields[5]));
            } catch (IllegalArgumentException exception) {
                throw new IllegalArgumentException("Invalid master CSV at line " + (i + 1), exception);
            }
        }
        return new CardMaster(cards);
    }
}
