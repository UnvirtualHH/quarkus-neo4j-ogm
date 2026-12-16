package de.prgrm.quarkus.neo4j.ogm.it.model;

import java.math.BigDecimal;
import java.time.*;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import de.prgrm.quarkus.neo4j.ogm.runtime.enums.Convert;
import de.prgrm.quarkus.neo4j.ogm.runtime.enums.EnumType;
import de.prgrm.quarkus.neo4j.ogm.runtime.enums.ReturnType;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.*;
import de.prgrm.quarkus.neo4j.ogm.runtime.model.GeoPoint;

/**
 * One field of every supported property type, plus {@code @Query} methods covering scalar, void and
 * projection edge cases.
 */
@NodeEntity
@GenerateRepository(GenerateRepository.RepositoryType.BOTH)
@Queries({
        @Query(name = "touchAll", cypher = "MATCH (n:TypeShowcase) SET n.touched = true RETURN count(n)", returnType = ReturnType.LONG),
        @Query(name = "countByQuery", cypher = "MATCH (n:TypeShowcase) WHERE n.text = $query RETURN count(n)", returnType = ReturnType.LONG),
        @Query(name = "existsByText", cypher = "MATCH (n:TypeShowcase) WHERE n.text = $text RETURN true", returnType = ReturnType.BOOLEAN),
        @Query(name = "maxCountByText", cypher = "MATCH (n:TypeShowcase) WHERE n.text = $class RETURN max(n.count)", returnType = ReturnType.LONG),
        @Query(name = "countVoid", cypher = "MATCH (n:TypeShowcase) RETURN count(n)", returnType = ReturnType.VOID),
        @Query(name = "markAllVoid", cypher = "MATCH (n:TypeShowcase) SET n.marked = true RETURN n", returnType = ReturnType.VOID, transactional = true),
        @Query(name = "view", cypher = "MATCH (n:TypeShowcase {id: $id}) RETURN n.id AS id, n.missing AS count, n.flag AS flag, n.level AS level, n.tags AS tags", resultClass = ShowcaseView.class)
})
public class TypeShowcase {

    @NodeId
    private String id;

    private boolean flag;

    private Boolean boxedFlag;

    private int count;

    private Integer boxedCount;

    private long big;

    private Long boxedBig;

    private double ratio;

    private Double boxedRatio;

    private float small;

    private Float boxedSmall;

    private short shortValue;

    private byte byteValue;

    private char initial;

    private String text;

    private byte[] bytes;

    private LocalDate date;

    private LocalDateTime dateTime;

    private LocalTime time;

    private Instant instant;

    private OffsetDateTime offsetDateTime;

    private ZonedDateTime zonedDateTime;

    private UUID ref;

    private UUID otherRef;

    private GeoPoint location;

    private List<String> tags;

    private List<Long> numbers;

    private Set<String> labels;

    @Enumerated
    private ShowcaseLevel level;

    @Enumerated(EnumType.ORDINAL)
    private ShowcaseLevel rank;

    private ShowcaseLevel plainLevel;

    @Convert(CentsConverter.class)
    private BigDecimal price;

    @Property(name = "display_name")
    private String displayName;

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public boolean isFlag() {
        return flag;
    }

    public void setFlag(boolean flag) {
        this.flag = flag;
    }

    public Boolean getBoxedFlag() {
        return boxedFlag;
    }

    public void setBoxedFlag(Boolean boxedFlag) {
        this.boxedFlag = boxedFlag;
    }

    public int getCount() {
        return count;
    }

    public void setCount(int count) {
        this.count = count;
    }

    public Integer getBoxedCount() {
        return boxedCount;
    }

    public void setBoxedCount(Integer boxedCount) {
        this.boxedCount = boxedCount;
    }

    public long getBig() {
        return big;
    }

    public void setBig(long big) {
        this.big = big;
    }

    public Long getBoxedBig() {
        return boxedBig;
    }

    public void setBoxedBig(Long boxedBig) {
        this.boxedBig = boxedBig;
    }

    public double getRatio() {
        return ratio;
    }

    public void setRatio(double ratio) {
        this.ratio = ratio;
    }

    public Double getBoxedRatio() {
        return boxedRatio;
    }

    public void setBoxedRatio(Double boxedRatio) {
        this.boxedRatio = boxedRatio;
    }

    public float getSmall() {
        return small;
    }

    public void setSmall(float small) {
        this.small = small;
    }

    public Float getBoxedSmall() {
        return boxedSmall;
    }

    public void setBoxedSmall(Float boxedSmall) {
        this.boxedSmall = boxedSmall;
    }

    public short getShortValue() {
        return shortValue;
    }

    public void setShortValue(short shortValue) {
        this.shortValue = shortValue;
    }

    public byte getByteValue() {
        return byteValue;
    }

    public void setByteValue(byte byteValue) {
        this.byteValue = byteValue;
    }

    public char getInitial() {
        return initial;
    }

    public void setInitial(char initial) {
        this.initial = initial;
    }

    public String getText() {
        return text;
    }

    public void setText(String text) {
        this.text = text;
    }

    public byte[] getBytes() {
        return bytes;
    }

    public void setBytes(byte[] bytes) {
        this.bytes = bytes;
    }

    public LocalDate getDate() {
        return date;
    }

    public void setDate(LocalDate date) {
        this.date = date;
    }

    public LocalDateTime getDateTime() {
        return dateTime;
    }

    public void setDateTime(LocalDateTime dateTime) {
        this.dateTime = dateTime;
    }

    public LocalTime getTime() {
        return time;
    }

    public void setTime(LocalTime time) {
        this.time = time;
    }

    public Instant getInstant() {
        return instant;
    }

    public void setInstant(Instant instant) {
        this.instant = instant;
    }

    public OffsetDateTime getOffsetDateTime() {
        return offsetDateTime;
    }

    public void setOffsetDateTime(OffsetDateTime offsetDateTime) {
        this.offsetDateTime = offsetDateTime;
    }

    public ZonedDateTime getZonedDateTime() {
        return zonedDateTime;
    }

    public void setZonedDateTime(ZonedDateTime zonedDateTime) {
        this.zonedDateTime = zonedDateTime;
    }

    public UUID getRef() {
        return ref;
    }

    public void setRef(UUID ref) {
        this.ref = ref;
    }

    public UUID getOtherRef() {
        return otherRef;
    }

    public void setOtherRef(UUID otherRef) {
        this.otherRef = otherRef;
    }

    public GeoPoint getLocation() {
        return location;
    }

    public void setLocation(GeoPoint location) {
        this.location = location;
    }

    public List<String> getTags() {
        return tags;
    }

    public void setTags(List<String> tags) {
        this.tags = tags;
    }

    public List<Long> getNumbers() {
        return numbers;
    }

    public void setNumbers(List<Long> numbers) {
        this.numbers = numbers;
    }

    public Set<String> getLabels() {
        return labels;
    }

    public void setLabels(Set<String> labels) {
        this.labels = labels;
    }

    public ShowcaseLevel getLevel() {
        return level;
    }

    public void setLevel(ShowcaseLevel level) {
        this.level = level;
    }

    public ShowcaseLevel getRank() {
        return rank;
    }

    public void setRank(ShowcaseLevel rank) {
        this.rank = rank;
    }

    public ShowcaseLevel getPlainLevel() {
        return plainLevel;
    }

    public void setPlainLevel(ShowcaseLevel plainLevel) {
        this.plainLevel = plainLevel;
    }

    public BigDecimal getPrice() {
        return price;
    }

    public void setPrice(BigDecimal price) {
        this.price = price;
    }

    public String getDisplayName() {
        return displayName;
    }

    public void setDisplayName(String displayName) {
        this.displayName = displayName;
    }
}
