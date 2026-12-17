package de.prgrm.quarkus.neo4j.ogm.it.modelbased;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import de.prgrm.quarkus.neo4j.ogm.it.model.Peer;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.errors.NotFoundRepositoryException;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.errors.RepositoryException;

/**
 * In-memory reference model of the {@link Peer} graph: what the database must contain after every operation,
 * derived from the documented semantics of the OGM, independently of its implementation.
 */
final class PeerModel {

    /** The relationship fields of {@link Peer}. */
    enum Field {
        FRIENDS("KNOWS", Kind.BOTH),
        NEIGHBOURS("NEAR", Kind.UNDIRECTED),
        REPORTS("REPORTS_TO", Kind.INCOMING),
        MENTOR("MENTORED_BY", Kind.OUTGOING),
        PEERS("PEERS_WITH", Kind.BOTH);

        final String type;
        final Kind kind;

        Field(String type, Kind kind) {
            this.type = type;
            this.kind = kind;
        }

        boolean single() {
            return this == MENTOR;
        }
    }

    enum Kind {
        BOTH,
        UNDIRECTED,
        INCOMING,
        OUTGOING
    }

    /** How the roots are written. */
    enum Mode {
        CREATE,
        UPDATE,
        MERGE
    }

    /**
     * One node of an object graph to save: its name and, per relationship field, the ids of its targets
     * ({@code null}: field not set). A single-valued field has at most one id.
     */
    record NodeSpec(String name, Map<Field, List<String>> relationships) {

        @Override
        public String toString() {
            Map<Field, List<String>> set = new TreeMap<>(relationships);
            return (name == null ? "null" : "\"" + name + "\"") + (set.isEmpty() ? "" : " " + set);
        }
    }

    /** The outcome the model expects from an operation that must fail. */
    static final class ExpectedFailure extends RuntimeException {
        final Class<? extends RuntimeException> type;

        ExpectedFailure(Class<? extends RuntimeException> type, String reason) {
            super(reason, null, false, false);
            this.type = type;
        }
    }

    private final Map<String, String> names = new TreeMap<>();
    /** Directed edges "TYPE from to"; NEAR as "NEAR a b" with a <= b. */
    private final Set<String> edges = new TreeSet<>();

    Set<String> ids() {
        return names.keySet();
    }

    /** Names by id ({@code null}: no name). */
    Map<String, String> nameById() {
        return java.util.Collections.unmodifiableMap(names);
    }

    /** Edges as "TYPE from to" (NEAR with its end points ordered). */
    Set<String> edges() {
        return java.util.Collections.unmodifiableSet(edges);
    }

    PeerModel copy() {
        PeerModel copy = new PeerModel();
        copy.names.putAll(names);
        copy.edges.addAll(edges);
        return copy;
    }

    void replaceWith(PeerModel other) {
        names.clear();
        names.putAll(other.names);
        edges.clear();
        edges.addAll(other.edges);
    }

    /** The distinct names in use. */
    List<String> names() {
        return names.values().stream().filter(java.util.Objects::nonNull).distinct().sorted().toList();
    }

    boolean exists(String id) {
        return names.containsKey(id);
    }

    // -------------------------------------------------------------------- writes

    /**
     * Saves an object graph: the roots are written according to the mode; related nodes that exist are only
     * linked, missing ones are created with their relationships (breadth-first, through created nodes only).
     * Roots' declared relationships are reconciled (added only on create).
     */
    void save(Mode mode, List<String> roots, Map<String, NodeSpec> graph, boolean withRelationships) {
        for (String root : roots) {
            if (mode == Mode.CREATE && exists(root)) {
                throw new ExpectedFailure(RepositoryException.class, root + " exists");
            }
            if (mode == Mode.UPDATE && !exists(root)) {
                throw new ExpectedFailure(NotFoundRepositoryException.class, root + " is missing");
            }
        }
        Set<String> rootSet = new LinkedHashSet<>(roots);
        List<String> created = new ArrayList<>();
        if (withRelationships) {
            Set<String> seen = new LinkedHashSet<>();
            List<String> frontier = unseenTargets(rootSet, graph, rootSet, seen);
            while (!frontier.isEmpty()) {
                List<String> newly = frontier.stream().filter(id -> !exists(id)).toList();
                created.addAll(newly);
                frontier = unseenTargets(newly, graph, rootSet, seen);
            }
        }
        for (String root : rootSet) {
            names.put(root, graph.get(root).name());
        }
        for (String id : created) {
            names.put(id, graph.get(id).name());
        }
        if (!withRelationships) {
            return;
        }
        for (String root : rootSet) {
            graph.get(root).relationships().forEach((field, targets) -> {
                if (mode != Mode.CREATE) {
                    unlinkAllBut(root, field, targets);
                }
                link(root, field, targets);
            });
        }
        for (String id : created) {
            graph.get(id).relationships().forEach((field, targets) -> link(id, field, targets));
        }
    }

    private static List<String> unseenTargets(Collection<String> sources, Map<String, NodeSpec> graph,
            Set<String> roots, Set<String> seen) {
        List<String> targets = new ArrayList<>();
        for (String source : sources) {
            for (List<String> ids : graph.get(source).relationships().values()) {
                for (String id : ids) {
                    if (!roots.contains(id) && seen.add(id)) {
                        targets.add(id);
                    }
                }
            }
        }
        return targets;
    }

    private void link(String source, Field field, List<String> targets) {
        for (String target : targets) {
            switch (field.kind) {
                case BOTH -> {
                    edges.add(edge(field.type, source, target));
                    edges.add(edge(field.type, target, source));
                }
                case UNDIRECTED -> edges.add(near(source, target));
                case INCOMING -> edges.add(edge(field.type, target, source));
                case OUTGOING -> edges.add(edge(field.type, source, target));
            }
        }
    }

    private void unlinkAllBut(String source, Field field, List<String> keep) {
        for (String other : new ArrayList<>(names.keySet())) {
            if (keep.contains(other)) {
                continue;
            }
            switch (field.kind) {
                case BOTH -> {
                    edges.remove(edge(field.type, source, other));
                    edges.remove(edge(field.type, other, source));
                }
                case UNDIRECTED -> edges.remove(near(source, other));
                case INCOMING -> edges.remove(edge(field.type, other, source));
                case OUTGOING -> edges.remove(edge(field.type, source, other));
            }
        }
    }

    void delete(Collection<String> ids) {
        for (String id : ids) {
            names.remove(id);
            edges.removeIf(e -> {
                String[] p = e.split(" ");
                return p[1].equals(id) || p[2].equals(id);
            });
        }
    }

    // -------------------------------------------------------------------- reads

    /** The targets of a relationship field of a node, as loaded: "id=name", sorted. */
    List<String> targets(String id, Field field) {
        Set<String> result = new TreeSet<>();
        for (String e : edges) {
            String[] p = e.split(" ");
            if (!p[0].equals(field.type)) {
                continue;
            }
            switch (field.kind) {
                case BOTH, UNDIRECTED -> {
                    if (p[1].equals(id)) {
                        result.add(p[2]);
                    }
                    if (p[2].equals(id)) {
                        result.add(p[1]);
                    }
                }
                case INCOMING -> {
                    if (p[2].equals(id)) {
                        result.add(p[1]);
                    }
                }
                case OUTGOING -> {
                    if (p[1].equals(id)) {
                        result.add(p[2]);
                    }
                }
            }
        }
        return result.stream().map(t -> t + "=" + names.get(t)).toList();
    }

    String name(String id) {
        return names.get(id);
    }

    /** The whole graph as sorted lines, comparable with a database snapshot. */
    List<String> snapshot() {
        List<String> lines = new ArrayList<>();
        names.forEach((id, name) -> lines.add("node " + id + (name == null ? "" : " name=" + name)));
        lines.addAll(edges.stream().map(e -> "edge " + e).toList());
        return lines.stream().sorted().toList();
    }

    static String edge(String type, String from, String to) {
        return type + " " + from + " " + to;
    }

    static String near(String a, String b) {
        return a.compareTo(b) <= 0 ? edge("NEAR", a, b) : edge("NEAR", b, a);
    }

    // -------------------------------------------------------------------- object graphs

    /**
     * Builds the object graph: one {@link Peer} instance per id, shared by every reference to it.
     */
    static Map<String, Peer> build(Map<String, NodeSpec> graph) {
        Map<String, Peer> peers = new HashMap<>();
        graph.forEach((id, spec) -> peers.put(id, new Peer(id, spec.name())));
        graph.forEach((id, spec) -> {
            Peer peer = peers.get(id);
            spec.relationships().forEach((field, targets) -> {
                List<Peer> list = new ArrayList<>(targets.stream().map(peers::get).toList());
                switch (field) {
                    case FRIENDS -> peer.setFriends(list);
                    case NEIGHBOURS -> peer.setNeighbours(list);
                    case REPORTS -> peer.setReports(list);
                    case MENTOR -> peer.setMentor(list.isEmpty() ? null : list.getFirst());
                    case PEERS -> peer.setPeers(list);
                }
            });
        });
        return peers;
    }

    /** The relationship targets of a loaded peer: "id=name", sorted; {@code null} if the field is null. */
    static List<String> loaded(Peer peer, Field field) {
        List<Peer> targets = switch (field) {
            case FRIENDS -> peer.getFriends();
            case NEIGHBOURS -> peer.getNeighbours();
            case REPORTS -> peer.getReports();
            case MENTOR -> peer.getMentor() == null ? List.of() : List.of(peer.getMentor());
            case PEERS -> peer.getPeers();
        };
        return targets == null ? null
                : targets.stream().map(p -> p.getId() + "=" + p.getName()).sorted().toList();
    }

    static Map<String, NodeSpec> copy(Map<String, NodeSpec> graph) {
        return new LinkedHashMap<>(graph);
    }
}
