# Customer support assistant with RAG

A Spring Boot and Spring AI example that answers questions from fictional returns, shipping, and warranty policies. It stores embeddings in MongoDB Atlas Vector Search and uses local Ollama models for retrieval and answers.

**Integration example:** This folder supplies Java classes, policy text, and configuration for an existing Spring Boot app. It is not a standalone Gradle project: no `build.gradle`, wrapper, or application class is included. Copy the files into your app and change the `com.example.support` package as needed.

## How it works

1. The ingestion job parses 36 sections from three policy files. Each section gets a stable ID such as `RETURNS-02`, a title, a source file, and its text.
2. Spring AI asks Ollama's `mxbai-embed-large` for a 1024-number embedding per section and stores everything in the `support_ai.support_policy_vectors` collection.
3. On a question, Spring AI embeds the question with the same model and retrieves up to four similar sections using the Atlas Vector Search index.
4. The controller sends the retrieved text to `mistral`, returns its answer, and lists the IDs of the sections actually retrieved.

Vector search is the retrieval step. Retrieving evidence and then generating an answer is RAG. The returned IDs show which passages entered the prompt; they do not prove that every passage supports every sentence.

## Files

| Path | Purpose |
| --- | --- |
| `src/main/resources/policies/returns-policy.txt` | 12 returns sections |
| `src/main/resources/policies/shipping-policy.txt` | 12 shipping sections |
| `src/main/resources/policies/warranty-policy.txt` | 12 warranty sections |
| `src/main/java/com/example/support/PolicyIngestionRunner.java` | One-time ingestion job |
| `src/main/java/com/example/support/SupportController.java` | Search, prompt, and response |
| `application-rag.yml.example` | Example YAML for the host app |

## Prerequisites

- An existing Spring Boot web app and compatible Spring AI BOM.
- Java and a Gradle wrapper supported by your Spring Boot version.
- A MongoDB Atlas cluster supporting Vector Search, a database user with appropriate access, and your IP in Atlas Network Access.
- Ollama running at `http://localhost:11434` with both models downloaded:

```bash
ollama pull mistral
ollama pull mxbai-embed-large
```

## 1. Add dependencies

Add to the existing `build.gradle`, using your current Spring Boot and Spring AI dependency management:

```gradle
dependencies {
    implementation 'org.springframework.boot:spring-boot-starter-web'
    implementation 'org.springframework.boot:spring-boot-starter-validation'
    implementation 'org.springframework.boot:spring-boot-starter-data-mongodb'
    implementation 'org.springframework.ai:spring-ai-starter-model-ollama'
    implementation 'org.springframework.ai:spring-ai-starter-vector-store-mongodb-atlas'
}
```

Use the synchronous MongoDB starter: it supplies the `MongoTemplate` bean required by the vector store. The reactive starter alone supplies a different bean.

## 2. Create the Atlas Vector Search index

In Compass, connect to your **Atlas cluster** and create database `support_ai` and collection `support_policy_vectors` if needed. Compass is a client; a local MongoDB connection is not an Atlas Vector Search cluster.

In the Atlas web UI, create a **Vector Search** index for that collection named `support_policy_index` with this JSON definition:

```json
{
  "fields": [
    {
      "type": "vector",
      "path": "embedding",
      "numDimensions": 1024,
      "similarity": "cosine"
    }
  ]
}
```

Wait for the index to become ready. The collection name, index name, path, and dimensions must agree with your app configuration. On an Atlas free cluster, create this index in the Atlas UI; programmatic creation can be unavailable.

## 3. Configure the application

Set an environment variable in the shell that starts the app. Keep credentials out of Git; URL-encode special characters in the URI credentials.

```bash
export MONGODB_URI='mongodb+srv://USER:PASSWORD@YOUR-CLUSTER.mongodb.net/'
```

For **Spring Boot 4**, merge these keys into `src/main/resources/application.properties`:

```properties
spring.mongodb.uri=${MONGODB_URI}
spring.mongodb.database=support_ai

spring.ai.ollama.base-url=http://localhost:11434
spring.ai.ollama.chat.model=mistral
spring.ai.ollama.embedding.model=mxbai-embed-large

spring.ai.vectorstore.mongodb.initialize-schema=false
spring.ai.vectorstore.mongodb.collection-name=support_policy_vectors
spring.ai.vectorstore.mongodb.index-name=support_policy_index
spring.ai.vectorstore.mongodb.path-name=embedding

app.ingest.enabled=false
```

For **Spring Boot 3**, change the first two keys to `spring.data.mongodb.uri` and `spring.data.mongodb.database`. The included `application-rag.yml.example` shows the Boot 4 YAML form. With `initialize-schema=false`, the Atlas index must already exist.

## 4. Ingest once

Copy the Java classes into your app's package and the three text files into `src/main/resources/policies/`. A `## ID | Title` heading begins each document. From the **host app root**, run:

```bash
./gradlew bootRun --args='--app.ingest.enabled=true --spring.main.web-application-type=none'
```

Look for `Ingested 36 policy sections.` Check that `support_ai.support_policy_vectors` contains 36 documents with embeddings. Run ingestion again after editing policies or changing the embedding model. The demo deletes those 36 IDs before adding the updated documents, so avoid querying during reingestion. Do not enable ingestion for normal startup.

## 5. Ask questions

Start the host app normally:

```bash
./gradlew bootRun
```

The example controller exposes `POST /api/support/ask`. If you put this logic in your existing `/task` controller, use `/task` instead.

```bash
curl -s -X POST http://localhost:8080/api/support/ask \
  -H 'Content-Type: application/json' \
  -d '{"question":"Can I return undamaged headphones after 20 days?"}'
```

Example response shape; wording, returned IDs, and ordering can vary:

```json
{
  "answer": "Undamaged headphones may be returned within 30 days of delivery. Provide an order number or proof of purchase.",
  "retrievedSectionIds": ["RETURNS-02", "RETURNS-01"]
}
```

### Test questions

| Question | Expected policy answer | Useful sections |
| --- | --- | --- |
| Can I return undamaged headphones after 20 days? | Yes, within 30 days of delivery. | `RETURNS-02` |
| Can I return an unopened accessory after 40 days? | Yes, within 45 days. | `RETURNS-05` |
| I received the wrong item. Who pays return shipping? | The store pays; contact support within 14 days. | `RETURNS-04`, `RETURNS-08` |
| My tracking has not changed for 5 business days. | Contact support with the order number. | `SHIPPING-07` |
| I dropped my headphones and cracked the case. Is that covered? | No, accidental damage is excluded. | `WARRANTY-02`, `WARRANTY-04` |
| What is your price-match policy? | The supplied policies do not say. | No supporting section |

Nearest-neighbor search may still return passages for an unsupported question. The prompt should lead the model to say it lacks the information rather than invent an answer.

## Troubleshooting

| Symptom | Action |
| --- | --- |
| `MongoTemplate` bean is missing | Add the synchronous `spring-boot-starter-data-mongodb` and check the property prefix for your Boot version. |
| `passages` returns `[]` | Query with `.topK(4).build()` and no similarity threshold. The earlier `0.65` cutoff filtered out relevant results in this sample. |
| Still no passages | Check 36 stored documents, an `embedding` field, the exact database/collection/index/path, ready index status, and the same embedding model during ingestion and queries. |
| Answer is unsupported | Inspect the retrieved passages. `topK` returns closest candidates even for unrelated questions; consider a grounded-answer check. |
| Dimension mismatch | Use 1024 dimensions for `mxbai-embed-large`; after switching embedding models, recreate the matching index and reingest. |

## Official references

- [Spring AI MongoDB Atlas Vector Store](https://docs.spring.io/spring-ai/reference/api/vectordbs/mongodb.html)
- [Spring AI Ollama embeddings](https://docs.spring.io/spring-ai/reference/api/embeddings/ollama-embeddings.html)
- [Spring Boot MongoDB configuration](https://docs.spring.io/spring-boot/reference/data/nosql.html)
- [MongoDB Vector Search troubleshooting](https://www.mongodb.com/docs/vector-search/troubleshooting/)
