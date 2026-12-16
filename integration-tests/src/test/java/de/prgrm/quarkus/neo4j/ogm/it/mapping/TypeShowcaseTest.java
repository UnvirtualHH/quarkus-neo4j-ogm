package de.prgrm.quarkus.neo4j.ogm.it.mapping;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;

import jakarta.inject.Inject;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Record;
import org.neo4j.driver.Session;
import org.neo4j.driver.Values;

import de.prgrm.quarkus.neo4j.ogm.it.model.ShowcaseLevel;
import de.prgrm.quarkus.neo4j.ogm.it.model.TypeShowcase;
import de.prgrm.quarkus.neo4j.ogm.it.model.TypeShowcaseBaseReactiveRepository;
import de.prgrm.quarkus.neo4j.ogm.it.model.TypeShowcaseBaseRepository;
import de.prgrm.quarkus.neo4j.ogm.it.model.TypeShowcaseMapper;
import de.prgrm.quarkus.neo4j.ogm.runtime.model.GeoPoint;
import io.quarkus.test.junit.QuarkusTest;

/**
 * Round-trips every supported property type through the generated mapper and Neo4j.
 */
@QuarkusTest
public class TypeShowcaseTest {

    /** Primitive fields: they cannot be null and are therefore always stored. */
    private static final Set<String> PRIMITIVES = Set.of("flag", "count", "big", "ratio", "small", "shortValue",
            "byteValue", "initial");

    @Inject
    TypeShowcaseBaseRepository repository;

    @Inject
    TypeShowcaseBaseReactiveRepository reactiveRepository;

    @Inject
    TypeShowcaseMapper mapper;

    @Inject
    Driver driver;

    @BeforeEach
    @AfterEach
    void clean() {
        run("MATCH (n:TypeShowcase) DETACH DELETE n");
    }

    @Test
    void everyTypeRoundTrips() {
        TypeShowcase original = full("full");
        repository.create(original);
        assertShowcaseEquals(original, repository.findById("full"));
        assertShowcaseEquals(original, reactiveRepository.findById("full").await().indefinitely());
    }

    @Test
    void storageForms() {
        repository.create(full("forms"));
        Record r = single("MATCH (n:TypeShowcase {id: 'forms'}) RETURN n.offsetDateTime.offset AS offset, "
                + "n.zonedDateTime.timezone AS zone, n.price AS price, n.display_name AS displayName, "
                + "n.displayName AS unnamed, n.level AS level, n.rank AS rank, n.plainLevel AS plain, "
                + "n.ref AS ref, n.labels AS labels, n.initial AS initial, n.small AS small, n.byteValue AS b");
        assertEquals("+02:00", r.get("offset").asString());
        assertEquals("Europe/Berlin", r.get("zone").asString());
        assertEquals(1999L, r.get("price").asLong(), "converter with Long graph type stores an integer");
        assertEquals("Display", r.get("displayName").asString());
        assertTrue(r.get("unnamed").isNull());
        assertEquals("HIGH", r.get("level").asString());
        assertEquals(ShowcaseLevel.MEDIUM.ordinal(), r.get("rank").asInt());
        assertEquals("LOW", r.get("plain").asString());
        assertEquals("00000000-0000-0000-0000-000000000001", r.get("ref").asString());
        assertEquals(List.of("b", "a"), r.get("labels").asList());
        assertEquals("Z", r.get("initial").asString());
        assertEquals(1.5d, r.get("small").asDouble());
        assertEquals(7L, r.get("b").asLong());
    }

    @Test
    void stringEdgeCases() {
        for (String text : List.of("", "emoji 🚀 äöü 中文", "x".repeat(100_000))) {
            TypeShowcase s = new TypeShowcase();
            s.setId("s" + text.length());
            s.setText(text);
            repository.create(s);
            assertEquals(text, repository.findById(s.getId()).getText());
        }
    }

    @Test
    void missingPropertiesGiveDefaults() {
        run("CREATE (:TypeShowcase {id: 'bare'})");
        TypeShowcase s = repository.findById("bare");
        assertFalse(s.isFlag());
        assertEquals(0, s.getCount());
        assertEquals(0L, s.getBig());
        assertEquals(0d, s.getRatio());
        assertEquals(0f, s.getSmall());
        assertEquals((short) 0, s.getShortValue());
        assertEquals((byte) 0, s.getByteValue());
        assertEquals('\0', s.getInitial());
        assertNull(s.getBoxedCount());
        assertNull(s.getTags());
        assertNull(s.getPrice());
        assertNull(s.getLevel());
    }

    @Test
    void lossyAndEmptyValuesAreRead() {
        run("CREATE (:TypeShowcase {id: 'lossy', small: 0.1, boxedSmall: 1.0E300, initial: '', shortValue: 12})");
        TypeShowcase s = repository.findById("lossy");
        assertEquals(0.1f, s.getSmall(), "float from a double value");
        assertEquals(Float.POSITIVE_INFINITY, s.getBoxedSmall());
        assertEquals('\0', s.getInitial(), "an empty string leaves the char default");
        assertEquals((short) 12, s.getShortValue());
    }

    @Test
    void unknownEnumNameFailsWithAClearMessage() {
        run("CREATE (:TypeShowcase {id: 'badEnum', level: 'NOPE'})");
        RuntimeException e = assertThrows(RuntimeException.class, () -> repository.findById("badEnum"));
        String message = messages(e);
        assertTrue(message.contains("TypeShowcase.level"), message);
        assertTrue(message.contains("'NOPE'"), message);
    }

    @Test
    void outOfRangeOrdinalFailsWithAClearMessage() {
        run("CREATE (:TypeShowcase {id: 'badOrdinal', rank: 99})");
        RuntimeException e = assertThrows(RuntimeException.class, () -> repository.findById("badOrdinal"));
        String message = messages(e);
        assertTrue(message.contains("TypeShowcase.rank"), message);
        assertTrue(message.contains("99"), message);
    }

    @Test
    void settingFieldsToNullRemovesThePropertiesOnUpdate() {
        repository.create(full("nulls"));
        TypeShowcase s = repository.findById("nulls");
        s.setBoxedFlag(null);
        s.setBoxedCount(null);
        s.setBoxedBig(null);
        s.setBoxedRatio(null);
        s.setBoxedSmall(null);
        s.setText(null);
        s.setBytes(null);
        s.setDate(null);
        s.setDateTime(null);
        s.setTime(null);
        s.setInstant(null);
        s.setOffsetDateTime(null);
        s.setZonedDateTime(null);
        s.setRef(null);
        s.setOtherRef(null);
        s.setLocation(null);
        s.setTags(null);
        s.setNumbers(null);
        s.setLabels(null);
        s.setLevel(null);
        s.setRank(null);
        s.setPlainLevel(null);
        s.setPrice(null);
        s.setDisplayName(null);
        repository.update(s);

        Set<String> keys = new HashSet<>(single("MATCH (n:TypeShowcase {id: 'nulls'}) RETURN keys(n) AS keys")
                .get("keys").asList(v -> v.asString()));
        Set<String> expected = new HashSet<>(PRIMITIVES);
        expected.add("id");
        assertEquals(expected, keys);

        TypeShowcase reloaded = repository.findById("nulls");
        assertNull(reloaded.getText());
        assertNull(reloaded.getPrice());
        assertNull(reloaded.getLocation());
    }

    @Test
    void propertyNamesOfTheMapper() {
        Set<String> names = mapper.getPropertyNames();
        assertTrue(names.contains("id"));
        assertTrue(names.contains("display_name"));
        assertFalse(names.contains("displayName"));
        assertTrue(names.contains("price"));
        assertTrue(names.contains("tags"));
        assertEquals(33, names.size(), names.toString());
    }

    static TypeShowcase full(String id) {
        TypeShowcase s = new TypeShowcase();
        s.setId(id);
        s.setFlag(true);
        s.setBoxedFlag(Boolean.FALSE);
        s.setCount(Integer.MAX_VALUE);
        s.setBoxedCount(-5);
        s.setBig(Long.MIN_VALUE);
        s.setBoxedBig(42L);
        s.setRatio(Math.PI);
        s.setBoxedRatio(-0.5);
        s.setSmall(1.5f);
        s.setBoxedSmall(2.25f);
        s.setShortValue(Short.MAX_VALUE);
        s.setByteValue((byte) 7);
        s.setInitial('Z');
        s.setText("text");
        s.setBytes(new byte[] { 1, 2, 3, -1 });
        s.setDate(LocalDate.of(2026, 12, 16));
        s.setDateTime(LocalDateTime.of(2026, 12, 16, 10, 15, 30, 123_456_789));
        s.setTime(LocalTime.of(23, 59, 1));
        s.setInstant(Instant.parse("2026-01-02T03:04:05.123456789Z"));
        s.setOffsetDateTime(OffsetDateTime.of(2026, 6, 1, 12, 0, 0, 0, ZoneOffset.ofHours(2)));
        s.setZonedDateTime(ZonedDateTime.of(2026, 6, 1, 12, 0, 0, 0, ZoneId.of("Europe/Berlin")));
        s.setRef(UUID.fromString("00000000-0000-0000-0000-000000000001"));
        s.setOtherRef(UUID.fromString("00000000-0000-0000-0000-000000000002"));
        s.setLocation(new GeoPoint(53.55, 9.99));
        s.setTags(List.of("x", "y"));
        s.setNumbers(List.of(1L, Long.MAX_VALUE));
        s.setLabels(new LinkedHashSet<>(List.of("b", "a")));
        s.setLevel(ShowcaseLevel.HIGH);
        s.setRank(ShowcaseLevel.MEDIUM);
        s.setPlainLevel(ShowcaseLevel.LOW);
        s.setPrice(new BigDecimal("19.99"));
        s.setDisplayName("Display");
        return s;
    }

    static void assertShowcaseEquals(TypeShowcase expected, TypeShowcase actual) {
        assertNotNull(actual);
        assertEquals(expected.getId(), actual.getId());
        assertEquals(expected.isFlag(), actual.isFlag());
        assertEquals(expected.getBoxedFlag(), actual.getBoxedFlag());
        assertEquals(expected.getCount(), actual.getCount());
        assertEquals(expected.getBoxedCount(), actual.getBoxedCount());
        assertEquals(expected.getBig(), actual.getBig());
        assertEquals(expected.getBoxedBig(), actual.getBoxedBig());
        assertEquals(expected.getRatio(), actual.getRatio());
        assertEquals(expected.getBoxedRatio(), actual.getBoxedRatio());
        assertEquals(expected.getSmall(), actual.getSmall());
        assertEquals(expected.getBoxedSmall(), actual.getBoxedSmall());
        assertEquals(expected.getShortValue(), actual.getShortValue());
        assertEquals(expected.getByteValue(), actual.getByteValue());
        assertEquals(expected.getInitial(), actual.getInitial());
        assertEquals(expected.getText(), actual.getText());
        assertArrayEquals(expected.getBytes(), actual.getBytes());
        assertEquals(expected.getDate(), actual.getDate());
        assertEquals(expected.getDateTime(), actual.getDateTime());
        assertEquals(expected.getTime(), actual.getTime());
        assertEquals(expected.getInstant(), actual.getInstant());
        assertEquals(expected.getOffsetDateTime(), actual.getOffsetDateTime(), "offset preserved");
        assertEquals(expected.getZonedDateTime(), actual.getZonedDateTime(), "zone preserved");
        assertEquals(expected.getRef(), actual.getRef());
        assertEquals(expected.getOtherRef(), actual.getOtherRef());
        assertEquals(expected.getLocation().getLatitude(), actual.getLocation().getLatitude(), 1e-9);
        assertEquals(expected.getLocation().getLongitude(), actual.getLocation().getLongitude(), 1e-9);
        assertEquals(expected.getTags(), actual.getTags());
        assertEquals(expected.getNumbers(), actual.getNumbers());
        assertEquals(new ArrayList<>(expected.getLabels()), new ArrayList<>(actual.getLabels()), "set order kept");
        assertEquals(expected.getLevel(), actual.getLevel());
        assertEquals(expected.getRank(), actual.getRank());
        assertEquals(expected.getPlainLevel(), actual.getPlainLevel());
        assertEquals(expected.getPrice(), actual.getPrice());
        assertEquals(expected.getDisplayName(), actual.getDisplayName());
    }

    private static String messages(Throwable e) {
        StringBuilder sb = new StringBuilder();
        for (Throwable t = e; t != null; t = t.getCause()) {
            sb.append(t).append(" | ");
        }
        return sb.toString();
    }

    private Record single(String cypher) {
        try (Session s = driver.session()) {
            return s.run(cypher).single();
        }
    }

    private void run(String cypher) {
        try (Session s = driver.session()) {
            s.run(cypher, Values.parameters()).consume();
        }
    }
}
