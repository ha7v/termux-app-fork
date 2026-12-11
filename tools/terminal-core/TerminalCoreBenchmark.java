package com.termux.terminal;

import com.sun.management.ThreadMXBean;

import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Host-only fixture; compile outside Android source sets with tools/terminal-core/benchmark.py. */
public final class TerminalCoreBenchmark {
    private static final ThreadMXBean ALLOC = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    private static final long THREAD = Thread.currentThread().getId();
    private static volatile Object sink;

    private static long allocated() {
        return ALLOC.getThreadAllocatedBytes(THREAD);
    }

    private static TerminalEmulator terminal(int width, int capacity) {
        return new TerminalEmulator(new TerminalTestCase.MockTerminalOutput(), width, 24, 13, 15, capacity, null);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void reflow() {
        // Warm both capacity cases without including construction in the measured allocation.
        for (int i = 0; i < 200; i++) terminal(80, 2000).resize(120, 24, 13, 15);
        for (int capacity : new int[]{2000, 50000}) {
            TerminalEmulator emulator = terminal(80, capacity);
            long before = allocated();
            emulator.resize(120, 24, 13, 15);
            long bytes = allocated() - before;
            int rows = 0;
            for (TerminalRow row : emulator.getScreen().mLines) if (row != null) rows++;
            require(rows == 24, "Reflow materialized unused history: " + rows);
            require(emulator.getScreen().mLines.length == capacity, "Reflow changed capacity");
            require(emulator.getScreen().getTranscriptText().isEmpty(), "Reflow changed blank text");
            System.out.printf("{\"metric\":\"reflow\",\"capacity\":%d,\"bytes\":%d,\"rows\":%d}%n", capacity, bytes, rows);
        }
    }

    private static void writes() {
        for (boolean wide : new boolean[]{false, true}) {
            for (int width : new int[]{80, 160, 320}) {
                StringBuilder builder = new StringBuilder();
                for (int row = 0; row < 400; row++) {
                    for (int c = 0; c < width; c += wide ? 2 : 1) builder.append(wide ? '界' : 'a');
                    builder.append("\r\n");
                }
                byte[] input = builder.toString().getBytes(StandardCharsets.UTF_8);
                TerminalEmulator emulator = terminal(width, 2000);
                for (int i = 0; i < 5; i++) emulator.append(input, input.length);
                long[] times = new long[7];
                long[] bytes = new long[7];
                for (int i = 0; i < 7; i++) {
                    long beforeBytes = allocated();
                    long before = System.nanoTime();
                    emulator.append(input, input.length);
                    times[i] = System.nanoTime() - before;
                    bytes[i] = allocated() - beforeBytes;
                }
                Arrays.sort(times);
                Arrays.sort(bytes);
                sink = emulator;
                System.out.printf("{\"metric\":\"%s_write\",\"width\":%d,\"rows\":400,\"median_ns\":%d,\"median_bytes\":%d}%n",
                    wide ? "wide" : "ascii", width, times[3], bytes[3]);
            }
        }
    }

    private static void copy(boolean verify) {
        for (boolean links : new boolean[]{false, true}) {
            TerminalRow row = new TerminalRow(120, TextStyle.NORMAL);
            for (int c = 0; c < 120; c++) row.setChar(c, 'a' + c % 26, TextStyle.NORMAL, links ? c + 1 : 0);
            for (int i = 0; i < 3000; i++) row.copyInterval(row, 0, 119, 1);
            long before = allocated();
            for (int i = 0; i < 10000; i++) row.copyInterval(row, 0, 119, 1);
            long bytes = allocated() - before;
            if (verify) require(bytes == 0, "Single-width self-copy allocated: " + bytes);
            sink = row;
            System.out.printf("{\"metric\":\"copy\",\"links\":%s,\"operations\":10000,\"bytes\":%d,\"bytes_per_op\":%.1f}%n",
                links, bytes, bytes / 10000.0);
        }
    }

    private static void countWrites(boolean verify) throws Exception {
        Field counter = TerminalRow.class.getField("benchmarkColumnScanSteps");
        for (int width : new int[]{80, 160, 320}) {
            TerminalRow row = new TerminalRow(width, TextStyle.NORMAL);
            counter.setLong(null, 0);
            for (int c = 0; c < width; c += 2) row.setChar(c, '界', TextStyle.NORMAL);
            long steps = counter.getLong(null);
            require(row.getSpaceUsed() == width / 2, "Wrong wide row length");
            for (int i = 0; i < row.getSpaceUsed(); i++) require(row.mText[i] == '界', "Wrong wide row text");
            if (verify) require(steps <= 2L * width, "Column location work is not linear: " + steps);
            System.out.printf("{\"metric\":\"wide_scan\",\"width\":%d,\"steps\":%d}%n", width, steps);
        }
    }

    public static void main(String[] args) throws Exception {
        boolean verify = args.length > 1 && args[1].equals("verify");
        if (args[0].equals("counts")) {
            countWrites(verify);
        } else {
            require(ALLOC.isThreadAllocatedMemorySupported(), "Thread allocation accounting unavailable");
            ALLOC.setThreadAllocatedMemoryEnabled(true);
            allocated();
            reflow();
            writes();
            copy(verify);
        }
    }
}
