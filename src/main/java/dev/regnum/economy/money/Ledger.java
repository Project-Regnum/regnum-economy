package dev.regnum.economy.money;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Append-only money ledger: one JSON line per movement, in monthly files under
 * {@code <world>/regnum_economy_ledger/}. Records ride inside the wallet journal (version 2), so a
 * committed transaction is written exactly once (also after replay) and a rolled-back one never.
 */
public final class Ledger {
    public static final String MINT = "mint";
    public static final String BURN = "burn";
    public static final String COIN_ITEMS = "coin_items";
    public static final String UNKNOWN = "unknown";
    static final String DIRECTORY = "regnum_economy_ledger";
    private static final int TEXT_LIMIT = 160;

    private Ledger() {
    }

    /** One movement of copper between two accounts. */
    public record Entry(String type, String source, String destination, long amount, String actor, String context) {
        public Entry {
            if (amount < 1 || source.equals(destination)) throw new IllegalArgumentException("Invalid ledger movement");
            actor = clip(actor);
            context = clip(context);
        }

        CompoundTag save() {
            CompoundTag tag = new CompoundTag();
            tag.putString("type", type);
            tag.putString("source", source);
            tag.putString("destination", destination);
            tag.putLong("amount", amount);
            tag.putString("actor", actor);
            tag.putString("context", context);
            return tag;
        }

        static Entry load(CompoundTag tag) {
            return new Entry(tag.getString("type"), tag.getString("source"), tag.getString("destination"),
                    tag.getLong("amount"), tag.getString("actor"), tag.getString("context"));
        }
    }

    /** A movement as read back from a ledger file. */
    public record Line(UUID tx, int seq, long time, Entry entry) {
    }

    // Account names used in source and destination.
    public static String player(UUID id) { return "player:" + id; }
    public static String treasury(String scope, UUID id) { return "treasury:" + scope + ":" + id; }
    public static String npc(UUID id) { return "npc:" + id; }
    public static String penalty(UUID id) { return "penalty:" + id; }
    public static String order(int id) { return "market_order:" + id; }
    public static String claim(String market, UUID owner) { return "market_claim:" + market + ":" + owner; }

    private static String clip(String value) {
        if (value == null) return "";
        return value.length() <= TEXT_LIMIT ? value : value.substring(0, TEXT_LIMIT);
    }

    /** Record a movement in the economy operation that is open on this server thread. */
    public static void record(MinecraftServer server, String type, String source, String destination, long amount,
                              String actor, String context) {
        if (amount == 0) return;
        WalletPersistence.current(server).record(new Entry(type, source, destination, amount, actor, context));
    }

    public static Path directory(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).resolve(DIRECTORY);
    }

    static Path file(MinecraftServer server, long time) {
        return directory(server).resolve(YearMonth.from(Instant.ofEpochMilli(time).atZone(ZoneOffset.UTC)) + ".jsonl");
    }

    static ListTag save(List<Entry> entries) {
        ListTag list = new ListTag();
        for (Entry entry : entries) list.add(entry.save());
        return list;
    }

    static List<Entry> load(ListTag list) {
        List<Entry> entries = new ArrayList<>();
        for (Tag value : list) entries.add(Entry.load((CompoundTag) value));
        return entries;
    }

    private static String json(UUID tx, int seq, long time, Entry entry) {
        JsonObject object = new JsonObject();
        object.addProperty("tx", tx.toString());
        object.addProperty("seq", seq);
        object.addProperty("time", time);
        object.addProperty("type", entry.type());
        object.addProperty("source", entry.source());
        object.addProperty("destination", entry.destination());
        object.addProperty("amount", entry.amount());
        object.addProperty("actor", entry.actor());
        object.addProperty("context", entry.context());
        return object.toString();
    }

    static Line parse(String text) {
        try {
            JsonObject object = JsonParser.parseString(text).getAsJsonObject();
            return new Line(UUID.fromString(object.get("tx").getAsString()), object.get("seq").getAsInt(),
                    object.get("time").getAsLong(), new Entry(object.get("type").getAsString(),
                    object.get("source").getAsString(), object.get("destination").getAsString(),
                    object.get("amount").getAsLong(), object.get("actor").getAsString(), object.get("context").getAsString()));
        } catch (RuntimeException invalid) {
            return null;
        }
    }

    private record TailState(long length, FileTime modified, UUID lastTx, Set<Integer> lastSeqs) {
    }

    private static final Map<Path, TailState> TAIL_CACHE = new HashMap<>();

    static void clearCache(MinecraftServer server) {
        Path prefix = directory(server).toAbsolutePath().normalize();
        TAIL_CACHE.keySet().removeIf(path -> path.startsWith(prefix));
    }

    /**
     * Append a committed transaction's records. Safe to repeat for the same transaction: a torn
     * last line is removed, and records of {@code tx} already at the end of the file are skipped.
     */
    static void append(MinecraftServer server, UUID tx, long time, List<Entry> entries) throws IOException {
        if (entries.isEmpty()) return;
        Path path = file(server, time).toAbsolutePath().normalize();
        Files.createDirectories(path.getParent());
        Set<Integer> present = findTailOrRepair(path, tx);
        StringBuilder text = new StringBuilder();
        Set<Integer> finalSeqs = new HashSet<>(present);
        for (int seq = 0; seq < entries.size(); seq++) {
            if (!present.contains(seq)) {
                text.append(json(tx, seq, time, entries.get(seq))).append('\n');
                finalSeqs.add(seq);
            }
        }
        if (text.isEmpty()) {
            cacheTail(path, tx, finalSeqs);
            return;
        }
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                StandardOpenOption.APPEND)) {
            ByteBuffer buffer = ByteBuffer.wrap(text.toString().getBytes(StandardCharsets.UTF_8));
            while (buffer.hasRemaining()) channel.write(buffer);
            channel.force(true);
            long size = channel.size();
            FileTime modified = Files.getLastModifiedTime(path);
            TAIL_CACHE.put(path, new TailState(size, modified, tx, Set.copyOf(finalSeqs)));
        } catch (IOException failure) {
            TAIL_CACHE.remove(path);
            throw failure;
        }
    }

    private static Set<Integer> findTailOrRepair(Path path, UUID tx) throws IOException {
        TailState cached = TAIL_CACHE.get(path);
        if (cached != null && Files.exists(path)) {
            BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class);
            if (attrs.size() == cached.length() && attrs.lastModifiedTime().equals(cached.modified())) {
                return tx.equals(cached.lastTx()) ? cached.lastSeqs() : Set.of();
            }
        }
        TAIL_CACHE.remove(path);
        return repairAndFindTail(path, tx);
    }

    private static void cacheTail(Path path, UUID tx, Set<Integer> seqs) throws IOException {
        if (Files.exists(path)) {
            BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class);
            TAIL_CACHE.put(path, new TailState(attrs.size(), attrs.lastModifiedTime(), tx, Set.copyOf(seqs)));
        }
    }

    /** Remove an incomplete final line and return the sequence numbers of {@code tx} at the file's end. */
    private static Set<Integer> repairAndFindTail(Path path, UUID tx) throws IOException {
        Set<Integer> present = new HashSet<>();
        if (Files.notExists(path)) return present;
        try (RandomAccessFile file = new RandomAccessFile(path.toFile(), "rw")) {
            long length = file.length();
            if (length == 0) return present;
            int window = (int) Math.min(length, 256 * 1024);
            byte[] tail = new byte[window];
            file.seek(length - window);
            file.readFully(tail);
            int end = window;
            if (tail[window - 1] != '\n') {
                int lastNewline = window - 1;
                while (lastNewline >= 0 && tail[lastNewline] != '\n') lastNewline--;
                long keep = length - window + lastNewline + 1;
                if (lastNewline < 0 && window < length) throw new IOException("Ledger has an unterminated oversized line");
                file.setLength(keep);
                file.getFD().sync();
                end = lastNewline + 1;
            }
            String text = new String(tail, 0, end, StandardCharsets.UTF_8);
            String[] lines = text.split("\n");
            for (int i = lines.length - 1; i >= 0; i--) {
                Line line = parse(lines[i]);
                if (line == null || !line.tx().equals(tx)) break;
                present.add(line.seq());
            }
        }
        return present;
    }

    /**
     * Read records touching {@code account}, newest first. Runs off the server thread: it only reads
     * files, and tolerates a line that is being appended at the same moment.
     */
    public static List<Line> history(Path directory, String account, int skip, int limit) throws IOException {
        return history(directory, account, null, skip, limit);
    }

    /**
     * Read records touching {@code account}, optionally filtered to exact {@code typeFilter}, newest first.
     */
    public static List<Line> history(Path directory, String account, String typeFilter, int skip, int limit) throws IOException {
        List<Line> result = new ArrayList<>();
        if (Files.notExists(directory)) return result;
        boolean filterType = typeFilter != null && !typeFilter.isEmpty();
        List<Path> files;
        try (Stream<Path> listing = Files.list(directory)) {
            files = listing.filter(path -> path.getFileName().toString().matches("\\d{4}-\\d{2}\\.jsonl"))
                    .sorted((a, b) -> b.getFileName().toString().compareTo(a.getFileName().toString())).toList();
        }
        int skipped = 0;
        for (Path path : files) {
            List<Line> matches = new ArrayList<>();
            try (Stream<String> lines = Files.lines(path, StandardCharsets.UTF_8)) {
                lines.filter(text -> text.contains(account)).map(Ledger::parse)
                        .filter(line -> line != null
                                && (line.entry().source().equals(account) || line.entry().destination().equals(account))
                                && (!filterType || line.entry().type().equals(typeFilter)))
                        .forEach(matches::add);
            }
            for (int i = matches.size() - 1; i >= 0; i--) {
                if (skipped < skip) {
                    skipped++;
                    continue;
                }
                result.add(matches.get(i));
                if (result.size() >= limit) return result;
            }
        }
        return result;
    }

    /** Total minted and burned copper for one UTC month, excluding {@code *_archive} rows. */
    public record Flow(long minted, long burned) { }

    public static Flow monthlyFlow(Path directory, YearMonth month) throws IOException {
        Path file = directory.resolve(month + ".jsonl");
        if (Files.notExists(file)) return new Flow(0, 0);
        long[] totals = {0, 0};
        try (Stream<String> lines = Files.lines(file, StandardCharsets.UTF_8)) {
            lines.map(Ledger::parse).filter(line -> line != null && !line.entry().type().endsWith("_archive"))
                    .forEach(line -> {
                        var entry = line.entry();
                        if (MINT.equals(entry.source())) {
                            totals[0] = entry.amount() > Long.MAX_VALUE - totals[0] ? Long.MAX_VALUE : totals[0] + entry.amount();
                        }
                        if (BURN.equals(entry.destination())) {
                            totals[1] = entry.amount() > Long.MAX_VALUE - totals[1] ? Long.MAX_VALUE : totals[1] + entry.amount();
                        }
                    });
        }
        return new Flow(totals[0], totals[1]);
    }

    /** Net copper change per player account in these records. */
    static Map<String, Long> playerDeltas(List<Entry> entries) {
        Map<String, Long> deltas = new LinkedHashMap<>();
        for (Entry entry : entries) {
            // Archive records document earlier history; they do not move copper now.
            if (entry.type().endsWith("_archive")) continue;
            if (entry.source().startsWith("player:")) deltas.merge(entry.source(), -entry.amount(), Long::sum);
            if (entry.destination().startsWith("player:")) deltas.merge(entry.destination(), entry.amount(), Long::sum);
        }
        return deltas;
    }
}
