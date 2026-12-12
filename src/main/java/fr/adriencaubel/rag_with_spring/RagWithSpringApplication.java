package fr.adriencaubel.rag_with_spring;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.ai.rag.generation.augmentation.ContextualQueryAugmenter;
import org.springframework.ai.rag.generation.augmentation.QueryAugmenter;
import org.springframework.ai.rag.postretrieval.document.DocumentPostProcessor;
import org.springframework.ai.rag.preretrieval.query.transformation.CompressionQueryTransformer;
import org.springframework.ai.rag.preretrieval.query.transformation.QueryTransformer;
import org.springframework.ai.rag.retrieval.search.DocumentRetriever;
import org.springframework.ai.rag.retrieval.search.VectorStoreDocumentRetriever;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

import java.util.Comparator;
import java.util.List;

@SpringBootApplication
public class RagWithSpringApplication {
	private static Logger log = LoggerFactory.getLogger(RagWithSpringApplication.class);

	public static void main(String[] args) {
		SpringApplication.run(RagWithSpringApplication.class, args);
	}

	@Bean
	ChatMemory chatMemory(ChatMemoryRepository chatMemoryRepository) {
		return MessageWindowChatMemory.builder()
				.chatMemoryRepository(chatMemoryRepository) // JdbcChatMemoryRepository (Postgres)
				.maxMessages(10)
				.build();
	}

	@Bean
	ChatClient defaultChatClient(ChatClient.Builder builder, VectorStore vectorStore, ChatMemory chatMemory) {
		return builder
				.defaultAdvisors(
						MessageChatMemoryAdvisor.builder(chatMemory).build(),   // 1st: load history, save the raw question
						RetrievalAugmentationAdvisor
								.builder()
								.queryTransformers(queryTransformer(builder))
								.documentRetriever(documentRetriever(vectorStore))
								.documentPostProcessors(documentPostProcessor())
								.queryAugmenter(queryAugmenter())
								.build()
				).build();
	}

	private QueryTransformer queryTransformer(ChatClient.Builder builder) {
		ChatClient.Builder rewriteBuilder = builder.clone();

		// 1. Pre-retrieval: turn the follow-up into a standalone question
		QueryTransformer queryTransformer = CompressionQueryTransformer.builder()
				.chatClientBuilder(rewriteBuilder)
				.build();

		return queryTransformer;
	}

	private DocumentRetriever documentRetriever(VectorStore vectorStore) {
		DocumentRetriever vectorRetriever = VectorStoreDocumentRetriever.builder()
				.vectorStore(vectorStore)
				.topK(5)
				.similarityThreshold(0.5)
				.build();

		DocumentRetriever loggingRetriever = query -> {
			List<Document> docs = vectorRetriever.retrieve(query);
			log.info("Rewritten query: {} -> {} chunk(s)", query.text(), docs.size());
			docs.forEach(d -> log.info("  score={} {}", d.getScore(),
					d.getText().substring(0, Math.min(80, d.getText().length())).replace('\n', ' ')));
			return docs;
		};

		return loggingRetriever;
	}

	private DocumentPostProcessor documentPostProcessor() {
		DocumentPostProcessor keepTop3 = (query, documents) -> documents.stream()
				.sorted(Comparator.comparing(Document::getScore, Comparator.reverseOrder()))
				.limit(3)
				.toList();

		return keepTop3;
	}

	private QueryAugmenter queryAugmenter() {
		QueryAugmenter queryAugmenter = ContextualQueryAugmenter.builder()
				.promptTemplate(new PromptTemplate("""
						Contexte:
						---------------------
						{context}
						---------------------
						
						Question: {query}
						
						Tu réponds UNIQUEMENT à partir du contexte fourni.
						Si le contexte ne contient pas la réponse, dis-le explicitement.
						Réponds en français.""")
				).emptyContextPromptTemplate(
						new PromptTemplate("Je ne trouve pas la réponse dans les documents.")
				).build();
		return queryAugmenter;
	}
}
