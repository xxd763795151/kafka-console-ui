package io.github.xxd763795151.kcu.beans.vo;

import org.apache.kafka.clients.admin.StreamsGroupDescription;
import org.apache.kafka.clients.admin.StreamsGroupTopologyDescription;
import org.apache.kafka.clients.admin.StreamsGroupTopologyDescriptionStatus;

import java.util.Collection;
import java.util.List;

public record StreamsTopology(StreamsGroupTopologyDescriptionStatus status, List<Subtopology> subtopologies,
                              List<GlobalStore> globalStores) {
    public record Subtopology(String id, List<Node> nodes) {}
    public record GlobalStore(Node source, Node processor) {}
    public record Node(String name, String type, List<String> topics, List<String> stores,
                       List<String> predecessors, List<String> successors) {}

    public static StreamsTopology from(StreamsGroupDescription group) {
        var status = group.topologyDescriptionStatus();
        return group.topologyDescription().map(topology -> new StreamsTopology(status,
                topology.subtopologies().stream().map(s -> new Subtopology(s.id(),
                        s.nodes().stream().map(StreamsTopology::node).toList())).toList(),
                topology.globalStores().stream().map(g -> new GlobalStore(node(g.source()), node(g.processor()))).toList()))
                .orElseGet(() -> new StreamsTopology(status, List.of(), List.of()));
    }

    private static Node node(StreamsGroupTopologyDescription.Node node) {
        var predecessors = sorted(node.predecessors());
        var successors = sorted(node.successors());
        if (node instanceof StreamsGroupTopologyDescription.Source source) {
            return new Node(node.name(), "Source", sorted(source.topics()), List.of(), predecessors, successors);
        }
        if (node instanceof StreamsGroupTopologyDescription.Processor processor) {
            return new Node(node.name(), "Processor", List.of(), sorted(processor.stores()), predecessors, successors);
        }
        if (node instanceof StreamsGroupTopologyDescription.Sink sink) {
            return new Node(node.name(), "Sink", sink.topic().stream().toList(), List.of(), predecessors, successors);
        }
        throw new IllegalArgumentException("Unknown Streams topology node: " + node.getClass().getName());
    }

    private static List<String> sorted(Collection<String> names) {
        return names.stream().sorted().toList();
    }
}
