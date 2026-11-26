package com.customersupport.assistance.configuration;

import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
@ConditionalOnProperty(name = "app.ingest.enabled", havingValue = "true")
public class PolicyIngestionRunner implements ApplicationRunner {

    private static final List<String> FILES = List.of(
        "returns-policy.txt", "shipping-policy.txt", "warranty-policy.txt");
    private static final Pattern HEADING = Pattern.compile(
        "(?m)^## ([A-Z]+-\\d{2}) \\| ([^\\r\\n]+)$");

    private final VectorStore vectorStore;

    public PolicyIngestionRunner(VectorStore vectorStore) {
        this.vectorStore = vectorStore;
    }

    @Override
    public void run(ApplicationArguments args) throws IOException {
        List<Document> documents = new ArrayList<>();
        for (String filename : FILES) {
            documents.addAll(parse(filename));
        }
        Set<String> uniqueIds = new HashSet<>();
        for (Document document : documents) {
            if (!uniqueIds.add(document.getId())) {
                throw new IllegalStateException("Duplicate section ID: " + document.getId());
            }
        }
        // This command runs only when explicitly enabled, with the web server disabled.
        // Remove the previous sample rows so a second run replaces rather than duplicates them.
        vectorStore.delete(documents.stream().map(Document::getId).toList());
        vectorStore.add(documents); // The configured EmbeddingModel computes and stores embeddings.
        System.out.println("Ingested " + documents.size() + " policy sections.");
    }

    private List<Document> parse(String filename) throws IOException {
        ClassPathResource resource = new ClassPathResource("policies/" + filename);
        String text;
        try (var input = resource.getInputStream()) {
            text = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }

        Matcher matcher = HEADING.matcher(text);
        List<Document> sections = new ArrayList<>();
        String previousId = null;
        String previousTitle = null;
        int bodyStart = -1;

        while (matcher.find()) {
            if (previousId != null) {
                sections.add(section(previousId, previousTitle, filename,
                    text.substring(bodyStart, matcher.start()).trim()));
            }
            previousId = matcher.group(1);
            previousTitle = matcher.group(2).trim();
            bodyStart = matcher.end();
        }
        if (previousId != null) {
            sections.add(section(previousId, previousTitle, filename,
                text.substring(bodyStart).trim()));
        }
        if (sections.isEmpty()) {
            throw new IllegalStateException("No sections found in " + filename);
        }
        return sections;
    }

    private Document section(String id, String title, String filename, String body) {
        if (body.isBlank()) {
            throw new IllegalStateException("Empty section: " + id);
        }
        return Document.builder().id(id).text(body)
            .metadata("title", title).metadata("source", filename).build();
    }
}
