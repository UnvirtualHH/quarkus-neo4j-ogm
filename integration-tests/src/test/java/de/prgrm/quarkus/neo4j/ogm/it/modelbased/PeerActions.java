package de.prgrm.quarkus.neo4j.ogm.it.modelbased;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import de.prgrm.quarkus.neo4j.ogm.it.model.Peer;
import de.prgrm.quarkus.neo4j.ogm.it.modelbased.PeerModel.ExpectedFailure;
import de.prgrm.quarkus.neo4j.ogm.it.modelbased.PeerModel.Field;
import de.prgrm.quarkus.neo4j.ogm.it.modelbased.PeerModel.Mode;
import de.prgrm.quarkus.neo4j.ogm.it.modelbased.PeerModel.NodeSpec;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.errors.NotFoundRepositoryException;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Filter;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Pageable;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Paged;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Sort;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.util.Sortable;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.Tuple;

/**
 * The operations of the model-based tests and their jqwik generators. Every action is plain data: it is
 * generated once and can be replayed (or dropped while shrinking) against any state.
 */
final class PeerActions {

    static final List<String> POOL = List.of("p0", "p1", "p2", "p3", "p4", "p5", "p6", "p7");

    private PeerActions() {
    }

    /** The OGM operations under test, blocking or reactive. */
    interface PeerStore {
        void create(Peer peer);

        void createAll(List<Peer> peers);

        void createAllBatch(List<Peer> peers);

        void update(Peer peer);

        void merge(Peer peer);

        void mergeAllBatch(List<Peer> peers);

        void deleteById(String id);

        void deleteAllByIds(List<Object> ids);

        Peer findById(String id);

        List<Peer> findAll();

        Paged<Peer> queryPaged(String baseCypher, Filter filter, Pageable pageable, Sortable sortable);

        /** Runs the work in one transaction, with a store bound to it; rolls back if the work throws. */
        void inTransaction(java.util.function.Consumer<PeerStore> work);
    }

    sealed interface Action {
        /** Applies the action to the model; throws {@link ExpectedFailure} (model unchanged) if it must fail. */
        void apply(PeerModel model);

        /** Runs the action against the OGM; reads are checked against the model as it was before. */
        void run(PeerStore store, PeerModel before);

        /** Simpler variants of this action, tried while shrinking a failing sequence. */
        default List<Action> simplifications() {
            return List.of();
        }
    }

    /** create / createAll / createAllBatch / update / merge / mergeAllBatch of an object graph. */
    record Save(Mode mode, List<String> roots, Map<String, NodeSpec> graph, boolean withRelationships)
            implements
                Action {

        @Override
        public void apply(PeerModel model) {
            model.save(mode, roots, graph, withRelationships);
        }

        @Override
        public void run(PeerStore store, PeerModel model) {
            Map<String, Peer> peers = PeerModel.build(graph);
            List<Peer> rootPeers = roots.stream().map(peers::get).toList();
            switch (mode) {
                case CREATE -> {
                    if (!withRelationships) {
                        store.createAllBatch(rootPeers);
                    } else if (rootPeers.size() == 1) {
                        store.create(rootPeers.getFirst());
                    } else {
                        store.createAll(rootPeers);
                    }
                }
                case UPDATE -> store.update(rootPeers.getFirst());
                case MERGE -> {
                    if (withRelationships) {
                        store.merge(rootPeers.getFirst());
                    } else {
                        store.mergeAllBatch(rootPeers);
                    }
                }
            }
        }

        @Override
        public List<Action> simplifications() {
            List<Action> simpler = new ArrayList<>();
            for (Map<String, NodeSpec> graph : simplerGraphs(graph, roots)) {
                simpler.add(new Save(mode, roots, graph, withRelationships));
            }
            if (roots.size() > 1) {
                for (String root : roots) {
                    List<String> fewer = roots.stream().filter(r -> !r.equals(root)).toList();
                    simpler.add(new Save(mode, fewer, reachable(graph, fewer), withRelationships));
                }
            }
            return simpler;
        }

        @Override
        public String toString() {
            String operation = switch (mode) {
                case CREATE -> !withRelationships ? "createAllBatch" : roots.size() == 1 ? "create" : "createAll";
                case UPDATE -> "update";
                case MERGE -> withRelationships ? "merge" : "mergeAllBatch";
            };
            return operation + " " + roots + " " + describe(graph);
        }
    }

    /**
     * Loads a peer, renames it and/or replaces some relationship fields, and saves it: the other fields keep
     * what was loaded, so saving them back must change nothing.
     */
    record LoadModifySave(String id, boolean rename, String newName, Map<Field, List<String>> replacements,
            Map<String, NodeSpec> newNodes) implements Action {

        @Override
        public void apply(PeerModel model) {
            if (!model.exists(id)) {
                throw new ExpectedFailure(NotFoundRepositoryException.class, id + " is missing");
            }
            Map<String, NodeSpec> graph = new LinkedHashMap<>();
            Map<Field, List<String>> relationships = new EnumMap<>(Field.class);
            for (Field field : Field.values()) {
                List<String> loaded = model.targets(id, field).stream().map(t -> t.substring(0, t.indexOf('=')))
                        .toList();
                for (String target : loaded) {
                    graph.putIfAbsent(target, new NodeSpec(model.name(target), Map.of()));
                }
                List<String> targets = replacements.getOrDefault(field, loaded);
                if (field.single() && targets.isEmpty()) {
                    continue; // a null single-valued field is not declared
                }
                relationships.put(field, targets);
            }
            graph.putAll(newNodes);
            graph.put(id, new NodeSpec(rename ? newName : model.name(id), relationships));
            model.save(Mode.UPDATE, List.of(id), graph, true);
        }

        @Override
        public void run(PeerStore store, PeerModel model) {
            Peer peer = store.findById(id);
            if (rename) {
                peer.setName(newName);
            }
            Map<String, Peer> fresh = PeerModel.build(newNodes);
            replacements.forEach((field, targets) -> {
                List<Peer> list = new ArrayList<>(targets.stream()
                        .map(t -> t.equals(id) ? peer : fresh.getOrDefault(t, new Peer(t))).toList());
                switch (field) {
                    case FRIENDS -> peer.setFriends(list);
                    case NEIGHBOURS -> peer.setNeighbours(list);
                    case REPORTS -> peer.setReports(list);
                    case MENTOR -> peer.setMentor(list.isEmpty() ? null : list.getFirst());
                    case PEERS -> peer.setPeers(list);
                }
            });
            store.update(peer);
        }

        @Override
        public List<Action> simplifications() {
            List<Action> simpler = new ArrayList<>();
            if (rename) {
                simpler.add(new LoadModifySave(id, false, null, replacements, newNodes));
            }
            for (Field field : replacements.keySet()) {
                Map<Field, List<String>> fewer = new EnumMap<>(Field.class);
                fewer.putAll(replacements);
                fewer.remove(field);
                simpler.add(new LoadModifySave(id, rename, newName, fewer, newNodes));
                List<String> targets = replacements.get(field);
                for (int i = 0; i < targets.size() && !field.single(); i++) {
                    Map<Field, List<String>> shorter = new EnumMap<>(Field.class);
                    shorter.putAll(replacements);
                    List<String> list = new ArrayList<>(targets);
                    list.remove(i);
                    shorter.put(field, list);
                    simpler.add(new LoadModifySave(id, rename, newName, shorter, newNodes));
                }
            }
            List<String> used = referenced(replacements).stream().filter(newNodes::containsKey).toList();
            Map<String, NodeSpec> usedNodes = reachable(newNodes, used);
            if (usedNodes.size() < newNodes.size()) {
                simpler.add(new LoadModifySave(id, rename, newName, replacements, usedNodes));
            }
            for (Map<String, NodeSpec> graph : simplerGraphs(newNodes, List.of())) {
                if (graph.keySet().containsAll(referenced(replacements))) {
                    simpler.add(new LoadModifySave(id, rename, newName, replacements, graph));
                }
            }
            return simpler;
        }

        @Override
        public String toString() {
            return "loadModifySave " + id + (rename ? " name=" + quote(newName) : "") + " " + replacements
                    + (newNodes.isEmpty() ? "" : " new " + describe(newNodes));
        }
    }

    record Delete(List<String> ids, boolean batch) implements Action {

        @Override
        public void apply(PeerModel model) {
            model.delete(ids);
        }

        @Override
        public void run(PeerStore store, PeerModel model) {
            if (batch) {
                store.deleteAllByIds(new ArrayList<>(ids));
            } else {
                store.deleteById(ids.getFirst());
            }
        }

        @Override
        public List<Action> simplifications() {
            return ids.size() < 2 ? List.of() : ids.stream().map(id -> (Action) new Delete(List.of(id), batch)).toList();
        }

        @Override
        public String toString() {
            return (batch ? "deleteAllByIds " : "deleteById ") + ids;
        }
    }

    /** findById: the name and every relationship field of the root as the model has them. */
    record Check(String id) implements Action {

        @Override
        public void apply(PeerModel model) {
            if (!model.exists(id)) {
                throw new ExpectedFailure(NotFoundRepositoryException.class, id + " is missing");
            }
        }

        @Override
        public void run(PeerStore store, PeerModel model) {
            assertLoaded(store.findById(id), model);
        }

        @Override
        public String toString() {
            return "findById " + id;
        }
    }

    /** findAll: every node, each with all its relationship fields. */
    record CheckAll() implements Action {

        @Override
        public void apply(PeerModel model) {
        }

        @Override
        public void run(PeerStore store, PeerModel model) {
            List<Peer> all = store.findAll();
            assertEquals(model.ids().stream().toList(), all.stream().map(Peer::getId).sorted().toList(), "findAll ids");
            all.forEach(peer -> assertLoaded(peer, model));
        }

        @Override
        public String toString() {
            return "findAll";
        }
    }

    /** The bases of {@link Query}: plain, a traversal, a traversal with its own WHERE. */
    enum Base {
        ALL("MATCH (n:Peer)"),
        HAS_FRIEND("MATCH (n:Peer)-[:KNOWS]-(:Peer)"),
        HAS_OTHER_FRIEND("MATCH (n:Peer)-[:KNOWS]-(f:Peer) WHERE f.id <> n.id");

        final String cypher;

        Base(String cypher) {
            this.cypher = cypher;
        }

        boolean matches(PeerModel model, String id) {
            List<String> friends = model.targets(id, Field.FRIENDS).stream().map(t -> t.substring(0, t.indexOf('=')))
                    .toList();
            return switch (this) {
                case ALL -> true;
                case HAS_FRIEND -> !friends.isEmpty();
                case HAS_OTHER_FRIEND -> friends.stream().anyMatch(f -> !f.equals(id));
            };
        }
    }

    /** A condition on a property ({@code name} or {@code id}) or a group, with Cypher's three-valued logic. */
    sealed interface Term {
    }

    record Condition(String property, Filter.Operator op, List<String> values) implements Term {
        Boolean test(String id, String name) {
            String v = property.equals("id") ? id : name;
            String x = values.isEmpty() ? null : values.getFirst();
            return switch (op) {
                case IS_NULL -> v == null;
                case IS_NOT_NULL -> v != null;
                case EQ -> x == null ? (Boolean) (v == null) : v == null ? null : v.equals(x);
                case NE -> x == null ? (Boolean) (v != null) : v == null ? null : !v.equals(x);
                case EQ_IGNORE_CASE -> x == null ? (Boolean) (v == null) : v == null ? null : lower(v).equals(lower(x));
                case NE_IGNORE_CASE -> x == null ? (Boolean) (v != null) : v == null ? null : !lower(v).equals(lower(x));
                case LT -> v == null ? null : v.compareTo(x) < 0;
                case LTE -> v == null ? null : v.compareTo(x) <= 0;
                case GT -> v == null ? null : v.compareTo(x) > 0;
                case GTE -> v == null ? null : v.compareTo(x) >= 0;
                case CONTAINS -> v == null ? null : lower(v).contains(lower(x));
                case STARTS_WITH -> v == null ? null : lower(v).startsWith(lower(x));
                case ENDS_WITH -> v == null ? null : lower(v).endsWith(lower(x));
                case IN -> v == null ? null : values.contains(v) ? Boolean.TRUE : values.contains(null) ? null : false;
                case BETWEEN -> and(v == null ? null : v.compareTo(values.get(0)) >= 0,
                        v == null ? null : v.compareTo(values.get(1)) <= 0);
            };
        }

        @Override
        public String toString() {
            return property + " " + op + (values.isEmpty() ? "" : " " + values.stream().map(PeerActions::quote).toList());
        }
    }

    record Group(boolean or, FilterSpec filter) implements Term {
        @Override
        public String toString() {
            return (or ? "OR " : "AND ") + filter;
        }
    }

    /** A filter: terms combined left to right; conditions with its connector, groups with their own. */
    record FilterSpec(boolean or, List<Term> terms) {

        Filter build() {
            Filter filter = or ? Filter.or() : Filter.and();
            for (Term term : terms) {
                if (term instanceof Condition c) {
                    filter.add(c.property(), c.op(), c.values().toArray());
                } else if (term instanceof Group g) {
                    if (g.or()) {
                        filter.or(g.filter().build());
                    } else {
                        filter.and(g.filter().build());
                    }
                }
            }
            return filter;
        }

        /** {@code null} if the filter is empty (no WHERE). */
        Boolean test(String id, String name) {
            Boolean result = null;
            boolean first = true;
            for (Term term : terms) {
                Boolean part;
                boolean termOr;
                if (term instanceof Condition c) {
                    part = c.test(id, name);
                    termOr = or;
                } else {
                    Group g = (Group) term;
                    if (g.filter().empty()) {
                        continue;
                    }
                    part = g.filter().test(id, name);
                    termOr = g.or();
                }
                if (first) {
                    result = part;
                    first = false;
                } else {
                    result = termOr ? PeerActions.or(result, part) : and(result, part);
                }
            }
            return first ? Boolean.TRUE : result;
        }

        boolean empty() {
            return terms.stream().allMatch(t -> t instanceof Group g && g.filter().empty());
        }

        @Override
        public String toString() {
            return (or ? "or" : "and") + terms;
        }
    }

    static Boolean and(Boolean a, Boolean b) {
        if (Boolean.FALSE.equals(a) || Boolean.FALSE.equals(b)) {
            return false;
        }
        return a == null || b == null ? null : true;
    }

    static Boolean or(Boolean a, Boolean b) {
        if (Boolean.TRUE.equals(a) || Boolean.TRUE.equals(b)) {
            return true;
        }
        return a == null || b == null ? null : false;
    }

    static String swapCase(String s) {
        StringBuilder swapped = new StringBuilder(s.length());
        for (char c : s.toCharArray()) {
            swapped.append(Character.isUpperCase(c) ? Character.toLowerCase(c) : Character.toUpperCase(c));
        }
        return swapped.toString();
    }

    private static String lower(String s) {
        return s.toLowerCase(java.util.Locale.ROOT);
    }

    record SortSpec(String property, boolean ascending) {
    }

    /** queryPaged: page content (with relationships) and total count as the model has them. */
    record Query(Base base, FilterSpec filter, int page, int size, List<SortSpec> sorts) implements Action {

        @Override
        public void apply(PeerModel model) {
        }

        @Override
        public void run(PeerStore store, PeerModel model) {
            Paged<Peer> result = store.queryPaged(base.cypher, filter.build(), Pageable.of(page, size),
                    Sortable.by(sorts.stream().map(s -> s.ascending() ? Sort.asc(s.property()) : Sort.desc(s.property()))
                            .toArray(Sort[]::new)));
            List<String> matching = model.ids().stream()
                    .filter(id -> base.matches(model, id) && Boolean.TRUE.equals(filter.test(id, model.name(id))))
                    .sorted(comparator(model)).toList();
            List<String> expected = matching.stream().skip((long) page * size).limit(size).toList();
            assertEquals(expected, result.content().stream().map(Peer::getId).toList(), "page content of " + this);
            assertEquals(matching.size(), result.totalElements(), "total of " + this);
            result.content().forEach(peer -> assertLoaded(peer, model));
        }

        private java.util.Comparator<String> comparator(PeerModel model) {
            java.util.Comparator<String> comparator = (a, b) -> 0;
            for (SortSpec sort : sorts) {
                java.util.Comparator<String> byValue = java.util.Comparator.comparing(
                        id -> sort.property().equals("id") ? id : model.name(id),
                        // Cypher: nulls last ascending, first descending
                        java.util.Comparator.nullsLast(java.util.Comparator.<String> naturalOrder()));
                comparator = comparator.thenComparing(sort.ascending() ? byValue : byValue.reversed());
            }
            return comparator;
        }

        @Override
        public List<Action> simplifications() {
            List<Action> simpler = new ArrayList<>();
            List<SortSpec> byId = List.of(new SortSpec("id", true));
            if (base != Base.ALL) {
                simpler.add(new Query(Base.ALL, filter, page, size, sorts));
            }
            if (page != 0 || size != 100 || !sorts.equals(byId)) {
                simpler.add(new Query(base, filter, 0, 100, byId));
            }
            if (filter.terms().size() > 1) {
                for (Term term : filter.terms()) {
                    FilterSpec one = term instanceof Group g ? g.filter() : new FilterSpec(filter.or(), List.of(term));
                    simpler.add(new Query(base, one, page, size, sorts));
                }
            }
            return simpler;
        }

        @Override
        public String toString() {
            return "queryPaged " + base + " " + filter + " page " + page + "/" + size + " " + sorts;
        }
    }

    /** Several actions in one transaction, optionally failing at the end: all or nothing. */
    record Atomic(List<Action> actions, boolean failAtEnd) implements Action {

        @Override
        public void apply(PeerModel model) {
            PeerModel copy = model.copy();
            for (Action action : actions) {
                action.apply(copy); // an expected failure fails the whole transaction
            }
            if (failAtEnd) {
                throw new ExpectedFailure(IllegalStateException.class, "rolled back on purpose");
            }
            model.replaceWith(copy);
        }

        @Override
        public void run(PeerStore store, PeerModel before) {
            store.inTransaction(tx -> {
                PeerModel model = before.copy();
                for (Action action : actions) {
                    PeerModel state = model.copy();
                    try {
                        action.apply(model);
                    } catch (ExpectedFailure e) {
                        // the OGM must throw too, which ends the transaction
                    }
                    action.run(tx, state);
                }
                if (failAtEnd) {
                    throw new IllegalStateException("rolled back on purpose");
                }
            });
        }

        @Override
        public List<Action> simplifications() {
            List<Action> simpler = new ArrayList<>();
            for (int i = 0; i < actions.size(); i++) {
                List<Action> fewer = new ArrayList<>(actions);
                fewer.remove(i);
                simpler.add(new Atomic(fewer, failAtEnd));
                simpler.add(actions.get(i));
            }
            if (failAtEnd) {
                simpler.add(new Atomic(actions, false));
            }
            return simpler;
        }

        @Override
        public String toString() {
            return "transaction" + (failAtEnd ? " (rolled back)" : "") + " " + actions;
        }
    }

    static void assertLoaded(Peer peer, PeerModel model) {
        String id = peer.getId();
        assertEquals(model.name(id), peer.getName(), id + ".name");
        for (Field field : Field.values()) {
            assertEquals(model.targets(id, field), PeerModel.loaded(peer, field), id + "." + field);
        }
    }

    // ------------------------------------------------------------------------ shrinking

    /**
     * Graphs with one relationship field, one target or one unreachable node less. Every graph keeps a spec
     * for every id it references.
     */
    static List<Map<String, NodeSpec>> simplerGraphs(Map<String, NodeSpec> graph, List<String> roots) {
        List<Map<String, NodeSpec>> simpler = new ArrayList<>();
        if (!roots.isEmpty()) {
            Map<String, NodeSpec> reachable = reachable(graph, roots);
            if (reachable.size() < graph.size()) {
                simpler.add(reachable);
            }
        }
        graph.forEach((id, spec) -> {
            for (Field field : spec.relationships().keySet()) {
                Map<Field, List<String>> fewer = new EnumMap<>(Field.class);
                fewer.putAll(spec.relationships());
                fewer.remove(field);
                simpler.add(with(graph, id, new NodeSpec(spec.name(), fewer), roots));
                List<String> targets = spec.relationships().get(field);
                for (int i = 0; i < targets.size() && !field.single(); i++) {
                    Map<Field, List<String>> shorter = new EnumMap<>(Field.class);
                    shorter.putAll(spec.relationships());
                    List<String> list = new ArrayList<>(targets);
                    list.remove(i);
                    shorter.put(field, list);
                    simpler.add(with(graph, id, new NodeSpec(spec.name(), shorter), roots));
                }
            }
            if (spec.name() != null) {
                simpler.add(with(graph, id, new NodeSpec(null, spec.relationships()), roots));
            }
        });
        return simpler;
    }

    private static Map<String, NodeSpec> with(Map<String, NodeSpec> graph, String id, NodeSpec spec,
            List<String> roots) {
        Map<String, NodeSpec> copy = new LinkedHashMap<>(graph);
        copy.put(id, spec);
        return roots.isEmpty() ? copy : reachable(copy, roots);
    }

    /** The specs reachable from the roots. */
    static Map<String, NodeSpec> reachable(Map<String, NodeSpec> graph, List<String> roots) {
        Map<String, NodeSpec> result = new LinkedHashMap<>();
        java.util.ArrayDeque<String> queue = new java.util.ArrayDeque<>(roots);
        while (!queue.isEmpty()) {
            String id = queue.poll();
            if (result.containsKey(id)) {
                continue;
            }
            NodeSpec spec = graph.get(id);
            if (spec == null) {
                continue; // not part of this graph (an existing node or the root)
            }
            result.put(id, spec);
            spec.relationships().values().forEach(queue::addAll);
        }
        return result;
    }

    private static Set<String> referenced(Map<Field, List<String>> relationships) {
        Set<String> ids = new LinkedHashSet<>();
        relationships.values().forEach(ids::addAll);
        return ids;
    }

    // ------------------------------------------------------------------------ generators

    private static final Arbitrary<String> NAMES = Arbitraries.frequencyOf(
            Tuple.of(6, Arbitraries.strings().alpha().ofMinLength(1).ofMaxLength(5)),
            Tuple.of(2, Arbitraries.strings().withChars("äöüß'\"\\ {}$`;").ofMinLength(1).ofMaxLength(4)))
            .injectNull(0.15);

    /** The next action, given the current state of the model: sometimes a transaction of several. */
    static Action next(PeerModel model) {
        if (Arbitraries.integers().between(0, 99).withDistribution(net.jqwik.api.RandomDistribution.uniform())
                .withoutEdgeCases().sample() >= 8) {
            return action(model).sample();
        }
        PeerModel copy = model.copy();
        List<Action> actions = new ArrayList<>();
        int count = Arbitraries.integers().between(2, 4).withDistribution(net.jqwik.api.RandomDistribution.uniform())
                .withoutEdgeCases().sample();
        for (int i = 0; i < count; i++) {
            Action action = action(copy).sample();
            try {
                action.apply(copy);
            } catch (ExpectedFailure e) {
                // also inside a transaction
            }
            actions.add(action);
        }
        return new Atomic(actions, Arbitraries.integers().between(0, 2)
                .withDistribution(net.jqwik.api.RandomDistribution.uniform()).withoutEdgeCases().sample() == 0);
    }

    /** A single action, given the current state of the model. */
    static Arbitrary<Action> action(PeerModel model) {
        List<String> existing = List.copyOf(model.ids());
        Arbitrary<String> any = Arbitraries.of(POOL);
        Arbitrary<String> mostlyExisting = existing.isEmpty() ? any
                : Arbitraries.frequencyOf(Tuple.of(9, Arbitraries.of(existing)), Tuple.of(1, any));
        List<String> missing = POOL.stream().filter(id -> !model.exists(id)).toList();
        Arbitrary<String> mostlyMissing = missing.isEmpty() ? any
                : Arbitraries.frequencyOf(Tuple.of(8, Arbitraries.of(missing)), Tuple.of(2, any));

        return Arbitraries.frequencyOf(
                Tuple.of(12, save(Mode.CREATE, mostlyMissing.map(List::of), true)),
                Tuple.of(6, save(Mode.CREATE, Arbitraries.of(POOL).set().ofMinSize(2).ofMaxSize(3)
                        .map(List::copyOf), true)),
                Tuple.of(4, save(Mode.CREATE, mostlyMissing.set().ofMinSize(1).ofMaxSize(3).map(List::copyOf),
                        false)),
                Tuple.of(14, save(Mode.UPDATE, mostlyExisting.map(List::of), true)),
                Tuple.of(10, save(Mode.MERGE, any.map(List::of), true)),
                Tuple.of(5, save(Mode.MERGE, any.set().ofMinSize(1).ofMaxSize(3).map(List::copyOf), false)),
                Tuple.of(20, loadModifySave(mostlyExisting)),
                Tuple.of(6, mostlyExisting.map(id -> new Delete(List.of(id), false))),
                Tuple.of(3, any.set().ofMinSize(1).ofMaxSize(3).map(ids -> new Delete(List.copyOf(ids), true))),
                Tuple.of(10, mostlyExisting.map(Check::new)),
                Tuple.of(4, Arbitraries.just(new CheckAll())),
                Tuple.of(12, query(model)))
                .withoutEdgeCases();
    }

    private static Arbitrary<Action> query(PeerModel model) {
        Arbitrary<SortSpec> sort = Combinators.combine(Arbitraries.of("name", "id"), Arbitraries.of(true, false))
                .as(SortSpec::new);
        Arbitrary<Action> paged = Combinators.combine(Arbitraries.of(Base.values()), filter(model, 2),
                Arbitraries.integers().between(0, 3), Arbitraries.integers().between(1, 5),
                sort.list().ofMinSize(1).ofMaxSize(2))
                .as((base, filter, page, size, sorts) -> {
                    List<SortSpec> all = new ArrayList<>(sorts);
                    if (all.stream().noneMatch(s -> s.property().equals("id"))) {
                        all.add(new SortSpec("id", true)); // a total order
                    }
                    return (Action) new Query(base, filter, page, size, all);
                });
        // one condition over all nodes: nothing else can hide a wrong result of the condition
        Arbitrary<Action> single = condition(model).map(condition -> (Action) new Query(Base.ALL,
                new FilterSpec(false, List.of(condition)), 0, 100, List.of(new SortSpec("id", true))));
        return Arbitraries.frequencyOf(Tuple.of(1, paged), Tuple.of(1, single));
    }

    private static Arbitrary<Term> condition(PeerModel model) {
        List<String> known = new ArrayList<>(model.names());
        known.addAll(POOL);
        // parts of names in use, some with the case of some letters swapped: what string matching must find
        Arbitrary<String> fragment = Arbitraries.of(known).flatMap(name -> Combinators.combine(
                Arbitraries.integers().between(0, name.length() - 1), Arbitraries.integers().between(1, name.length()),
                Arbitraries.of(true, false))
                .as((from, length, swap) -> {
                    String part = name.substring(from, Math.min(name.length(), from + length));
                    return swap ? swapCase(part) : part;
                }));
        Arbitrary<String> value = Arbitraries.frequencyOf(
                Tuple.of(4, Arbitraries.of(known)),
                Tuple.of(2, Arbitraries.of(known).map(PeerActions::swapCase)),
                Tuple.of(4, fragment),
                Tuple.of(2, NAMES.filter(java.util.Objects::nonNull)),
                Tuple.of(2, Arbitraries.strings().withChars("abcABCäßp1' ").ofMinLength(1).ofMaxLength(2)));
        // case-insensitive string matching is the easiest to get subtly wrong: weighted up, with values
        // whose case differs from the names
        List<Tuple.Tuple2<Integer, Filter.Operator>> weighted = new ArrayList<>();
        for (Filter.Operator op : Filter.Operator.values()) {
            weighted.add(Tuple.of(op.name().contains("IGNORE_CASE") || op.name().endsWith("WITH")
                    || op == Filter.Operator.CONTAINS ? 3 : 1, op));
        }
        Arbitrary<String> caseVariant = Arbitraries.frequencyOf(Tuple.of(1, value),
                Tuple.of(2, fragment.map(PeerActions::swapCase)));
        return Combinators.combine(Arbitraries.of("name", "name", "name", "id"),
                Arbitraries.frequency(weighted), caseVariant, value,
                value.injectNull(0.3), value.injectNull(0.2))
                .as((property, op, a, b, maybe, maybeToo) -> {
                    List<String> values = switch (op) {
                        case IS_NULL, IS_NOT_NULL -> List.of();
                        case EQ, NE -> java.util.Collections.singletonList(maybe);
                        case EQ_IGNORE_CASE, NE_IGNORE_CASE -> java.util.Collections.singletonList(
                                maybe == null ? null : a);
                        case BETWEEN -> List.of(a, b);
                        case IN -> java.util.Arrays.asList(a, maybe, maybeToo);
                        default -> List.of(a);
                    };
                    return (Term) new Condition(property, op, values);
                });
    }

    private static Arbitrary<FilterSpec> filter(PeerModel model, int depth) {
        Arbitrary<Term> condition = condition(model);
        Arbitrary<Term> term = depth <= 1 ? condition
                : Arbitraries.frequencyOf(Tuple.of(4, condition),
                        Tuple.of(1, Combinators.combine(Arbitraries.of(true, false), filter(model, depth - 1))
                                .as((or, group) -> (Term) new Group(or, group))));
        return Combinators.combine(Arbitraries.of(true, false), term.list().ofMaxSize(3)).as(FilterSpec::new);
    }

    private static Arbitrary<Action> save(Mode mode, Arbitrary<List<String>> roots, boolean withRelationships) {
        return roots.flatMap(rootIds -> Arbitraries.of(POOL).set().ofMaxSize(withRelationships ? 4 : 0)
                .flatMap(extra -> {
                    Set<String> participants = new LinkedHashSet<>(rootIds);
                    participants.addAll(extra);
                    return graph(List.copyOf(participants), withRelationships)
                            .map(graph -> (Action) new Save(mode, rootIds, graph, withRelationships));
                }));
    }

    private static Arbitrary<Action> loadModifySave(Arbitrary<String> ids) {
        return ids.flatMap(id -> Arbitraries.of(POOL.stream().filter(p -> !p.equals(id)).toList()).set()
                .ofMaxSize(3)
                .flatMap(extra -> {
                    List<String> targets = new ArrayList<>(extra);
                    targets.add(id); // self references
                    return Combinators.combine(
                            Arbitraries.of(true, false).flatMap(rename -> NAMES.map(name -> Tuple.of(rename, name))),
                            Arbitraries.of(Field.values()).set().ofMaxSize(3)
                                    .flatMap(fields -> relationships(List.copyOf(fields), targets, 0.0)),
                            graph(List.copyOf(extra), true))
                            .as((rename, replacements, newNodes) -> (Action) new LoadModifySave(id, rename.get1(),
                                    rename.get2(), replacements, newNodes));
                }));
    }

    /** One spec per participant, relationships only between participants. */
    private static Arbitrary<Map<String, NodeSpec>> graph(List<String> participants, boolean withRelationships) {
        Arbitrary<NodeSpec> node = Combinators.combine(NAMES,
                withRelationships ? relationships(List.of(Field.values()), participants, 0.35)
                        : Arbitraries.just(Map.<Field, List<String>> of()))
                .as(NodeSpec::new);
        return node.list().ofSize(participants.size()).map(specs -> {
            Map<String, NodeSpec> graph = new LinkedHashMap<>();
            for (int i = 0; i < participants.size(); i++) {
                graph.put(participants.get(i), specs.get(i));
            }
            return graph;
        });
    }

    /** For each field, a list of targets (single-valued: exactly one), or unset with the given probability. */
    private static Arbitrary<Map<Field, List<String>>> relationships(List<Field> fields, List<String> targets,
            double unset) {
        if (fields.isEmpty() || targets.isEmpty()) {
            return Arbitraries.just(Map.of());
        }
        List<Arbitrary<Tuple.Tuple2<Field, List<String>>>> perField = new ArrayList<>();
        for (Field field : fields) {
            Arbitrary<List<String>> list = field.single() ? Arbitraries.of(targets).map(List::of)
                    : Arbitraries.of(targets).list().ofMaxSize(3);
            perField.add(list.injectNull(unset).map(l -> Tuple.of(field, l)));
        }
        return Combinators.combine(perField).as(tuples -> {
            Map<Field, List<String>> relationships = new EnumMap<>(Field.class);
            for (Tuple.Tuple2<Field, List<String>> t : tuples) {
                if (t.get2() != null) {
                    relationships.put(t.get1(), t.get2());
                }
            }
            return relationships;
        });
    }

    static String describe(Map<String, NodeSpec> graph) {
        return graph.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue())
                .collect(Collectors.joining(", ", "{", "}"));
    }

    static String quote(String name) {
        return name == null ? "null" : "\"" + name + "\"";
    }
}
