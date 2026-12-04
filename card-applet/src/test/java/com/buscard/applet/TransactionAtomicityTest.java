package com.buscard.applet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Kiểm tra mã nguồn applet: bên trong giao dịch (giữa beginTransaction và commitTransaction, kể cả các hàm được gọi từ
 * đó), không được ghi vào mảng lưu bền bằng {@code Util.arrayFillNonAtomic}/{@code arrayCopyNonAtomic}. Hai hàm này
 * không tham gia giao dịch: mất điện trước commit thì phần còn lại được khôi phục nhưng phần ghi NonAtomic thì không.
 *
 * <p>JCardSim không mô phỏng việc khôi phục giao dịch khi mất điện, nên lỗi này không thể bắt bằng cách chạy APDU;
 * test đọc mã nguồn thay thế.
 */
class TransactionAtomicityTest {

    private static final Path SRC = Path.of("src/main/java/com/buscard/applet");

    /** Mảng tạm (RAM) hoặc bộ đệm APDU: ghi NonAtomic vào đây trong giao dịch là hợp lệ. */
    private static final Set<String> TRANSIENT = Set.of("scratch", "challenge", "buf");

    private static final Pattern METHOD = Pattern.compile(
            "(?:static|void|boolean|short|byte)\\s+[\\w\\[\\]<>]*\\s*(\\w+)\\s*\\([^;{)]*\\)\\s*\\{");
    private static final Pattern CALL = Pattern.compile("\\b(\\w+)\\s*\\(");
    private static final Pattern NON_ATOMIC = Pattern.compile("Util\\.array(Fill|Copy)NonAtomic\\s*\\(");

    @Test
    void noNonAtomicWriteToPersistentArraysInsideATransaction() throws IOException {
        String code = sources();
        Map<String, List<String>> bodies = methodBodies(code);

        // Các khối giao dịch, cùng thân mọi hàm của applet được gọi (trực tiếp hoặc gián tiếp) từ đó.
        List<String> blocks = transactionBlocks(code);
        assertTrue(blocks.size() >= 8, "chỉ tìm thấy " + blocks.size() + " khối giao dịch");
        Deque<String> todo = new ArrayDeque<>(blocks);
        Set<String> visited = new HashSet<>();
        List<String> violations = new ArrayList<>();
        while (!todo.isEmpty()) {
            String block = todo.pop();
            violations.addAll(persistentNonAtomicWrites(block));
            Matcher m = CALL.matcher(block);
            while (m.find()) {
                String name = m.group(1);
                if (bodies.containsKey(name) && visited.add(name)) {
                    todo.addAll(bodies.get(name));
                }
            }
        }
        assertTrue(visited.contains("recordTx"), "recordTx phải được xét vì nó chạy trong giao dịch");
        assertEquals(List.of(), violations, "ghi NonAtomic vào mảng lưu bền trong giao dịch");
    }

    @Test
    void theCheckerSeesAPersistentNonAtomicWrite() {
        assertEquals(List.of("rec"), persistentNonAtomicWrites("Util.arrayFillNonAtomic(rec, REC_ROUTE, (short) 2, (byte) 0);"));
        assertEquals(List.of("a.balance"), persistentNonAtomicWrites(
                "Util.arrayCopyNonAtomic(scratch, S_AMOUNT, a.balance, (short) 0, AMOUNT_LEN);"));
        assertEquals(List.of(), persistentNonAtomicWrites(
                "Util.arrayFillNonAtomic(a.scratch, S_DIGEST, S_AMOUNT, (byte) 0);"));
        assertEquals(List.of(), persistentNonAtomicWrites(
                "Util.arrayCopyNonAtomic(a.lastRecord, (short) 0, buf, (short) 0, REC_LEN);"));
    }

    // ------------------------------------------------------------------ đọc mã nguồn

    private static String sources() throws IOException {
        StringBuilder sb = new StringBuilder();
        try (Stream<Path> files = Files.list(SRC)) {
            for (Path p : files.filter(f -> f.toString().endsWith(".java")).sorted().toList()) {
                sb.append(Files.readString(p).replaceAll("//[^\\n]*", "")).append('\n');
            }
        }
        return sb.toString();
    }

    private static List<String> transactionBlocks(String code) {
        List<String> out = new ArrayList<>();
        int from = 0;
        while (true) {
            int b = code.indexOf("JCSystem.beginTransaction()", from);
            if (b < 0) {
                return out;
            }
            int c = code.indexOf("JCSystem.commitTransaction()", b);
            out.add(code.substring(b, c));
            from = c;
        }
    }

    private static Map<String, List<String>> methodBodies(String code) {
        Map<String, List<String>> out = new HashMap<>();
        Matcher m = METHOD.matcher(code);
        while (m.find()) {
            int open = m.end() - 1;
            int close = matching(code, open, '{', '}');
            out.computeIfAbsent(m.group(1), k -> new ArrayList<>()).add(code.substring(open + 1, close));
        }
        return out;
    }

    /** Đích ghi của mọi lệnh NonAtomic trong đoạn mã mà không phải mảng tạm. */
    static List<String> persistentNonAtomicWrites(String block) {
        List<String> out = new ArrayList<>();
        Matcher m = NON_ATOMIC.matcher(block);
        while (m.find()) {
            int open = m.end() - 1;
            List<String> args = topLevelArgs(block.substring(open + 1, matching(block, open, '(', ')')));
            String dest = args.get(m.group(1).equals("Fill") ? 0 : 2).trim();
            String bare = dest.startsWith("a.") ? dest.substring(2) : dest;
            if (!TRANSIENT.contains(bare)) {
                out.add(dest);
            }
        }
        return out;
    }

    private static List<String> topLevelArgs(String s) {
        List<String> out = new ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '(') {
                depth++;
            } else if (ch == ')') {
                depth--;
            } else if (ch == ',' && depth == 0) {
                out.add(s.substring(start, i));
                start = i + 1;
            }
        }
        out.add(s.substring(start));
        return out;
    }

    private static int matching(String s, int open, char o, char c) {
        int depth = 0;
        for (int i = open; i < s.length(); i++) {
            if (s.charAt(i) == o) {
                depth++;
            } else if (s.charAt(i) == c && --depth == 0) {
                return i;
            }
        }
        throw new IllegalStateException("không khớp ngoặc tại " + open);
    }
}
