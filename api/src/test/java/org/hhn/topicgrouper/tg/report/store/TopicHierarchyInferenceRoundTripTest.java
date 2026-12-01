package org.hhn.topicgrouper.tg.report.store;

import java.io.File;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import junit.framework.TestCase;

import org.hhn.topicgrouper.doc.Document;
import org.hhn.topicgrouper.doc.DocumentProvider.Vocab;
import org.hhn.topicgrouper.doc.impl.DefaultDocumentProvider;
import org.hhn.topicgrouper.doc.impl.DefaultVocab;
import org.hhn.topicgrouper.tg.TGSolution;
import org.hhn.topicgrouper.tg.TGSolutionListener;
import org.hhn.topicgrouper.tg.TGSolutionListenerMultiplexer;
import org.hhn.topicgrouper.tg.impl.EHACTopicGrouper;
import org.hhn.topicgrouper.tg.report.MindMapSolutionReporter;
import org.hhn.topicgrouper.tg.validation.TGPerplexityCalculator;

/**
 * Proves that a trained Topic Grouper model can be persisted (Java object
 * serialization and JSON), reloaded in a fresh object graph and used for
 * inference on unseen documents with exactly the same results as the model
 * that was live in the solver.
 */
public class TopicHierarchyInferenceRoundTripTest extends TestCase {
	private static final int THEMES = 3;
	private static final int WORDS_PER_THEME = 15;
	private static final int[] TOPIC_COUNTS = { 1, 2, THEMES, 7 };

	private DefaultDocumentProvider<String> train;
	private DefaultDocumentProvider<String> test;
	private TopicHierarchy<String> hierarchy;
	/** Perplexity of the live solver solution on the test documents, per number of topics. */
	private final Map<Integer, Double> livePerplexity = new HashMap<Integer, Double>();
	/** Topic of every word in the live solver solution, per number of topics. */
	private final Map<Integer, Set<Set<String>>> liveWordTopics = new HashMap<Integer, Set<Set<String>>>();

	private static void fill(DefaultDocumentProvider<String> p, Random random, int docsPerTheme) {
		for (int theme = 0; theme < THEMES; theme++) {
			for (int i = 0; i < docsPerTheme; i++) {
				DefaultDocumentProvider<String>.DefaultDocument d = p.newDocument();
				for (int j = 0; j < 25; j++) {
					d.addWord("t" + theme + "w" + random.nextInt(WORDS_PER_THEME));
				}
			}
		}
	}

	@Override
	protected void setUp() {
		train = new DefaultDocumentProvider<String>();
		fill(train, new Random(11), 40);
		// Held-out documents over the training vocabulary (perplexity requires identical vocabularies).
		test = new DefaultDocumentProvider<String>((DefaultVocab<String>) train.getVocab());
		fill(test, new Random(12), 5);
		assertEquals("test documents must not add words", THEMES * WORDS_PER_THEME,
				train.getVocab().getNumberOfWords());

		final TGPerplexityCalculator<String> calc = new TGPerplexityCalculator<String>();
		calc.init();
		MindMapSolutionReporter<String> reporter = new MindMapSolutionReporter<String>(5, false, 1.1, 0);
		TGSolutionListenerMultiplexer<String> listeners = new TGSolutionListenerMultiplexer<String>();
		listeners.addSolutionListener(reporter);
		listeners.addSolutionListener(new TGSolutionListener<String>() {
			public void beforeInitialization(int maxTopics, int documents) {
			}

			public void initalizing(double percentage) {
			}

			public void initialized(TGSolution<String> initialSolution) {
			}

			public void updatedSolution(int newTopicIndex, int oldTopicIndex, double improvement, int t1Size,
					int t2Size, TGSolution<String> solution) {
				int n = solution.getNumberOfTopics();
				for (int k : TOPIC_COUNTS) {
					if (k == n) {
						calc.setSolution(solution);
						livePerplexity.put(n, calc.computePerplexity(test));
						liveWordTopics.put(n, wordTopics(solution));
					}
				}
			}

			public void done() {
			}
		});
		new EHACTopicGrouper<String>(1, train, 1).solve(listeners);
		hierarchy = reporter.getHierarchy();
		assertEquals(TOPIC_COUNTS.length, livePerplexity.size());
	}

	/**
	 * The partition of the vocabulary into topics, by word (topic ids are internal: the solver uses
	 * array positions, a stored hierarchy uses node ids).
	 */
	private static Set<Set<String>> wordTopics(TGSolution<String> s) {
		Map<Integer, Set<String>> byTopic = new HashMap<Integer, Set<String>>();
		Vocab<String> vocab = s.getVocab();
		for (int w = 0; w < vocab.getNumberOfWords(); w++) {
			int topic = s.getTopicForWord(w);
			Set<String> words = byTopic.get(topic);
			if (words == null) {
				words = new HashSet<String>();
				byTopic.put(topic, words);
			}
			words.add(vocab.getWord(w));
		}
		return new HashSet<Set<String>>(byTopic.values());
	}

	public void testObjectSerializedModelInfersLikeTrainedModel() throws Exception {
		File file = File.createTempFile("tg-model", ".ser");
		try {
			new TopicHierarchyObjectWriter<String>().write(hierarchy, file);
			assertInfersLikeLiveModel(new TopicHierarchyObjectReader<String>().read(file));
		} finally {
			file.delete();
		}
	}

	public void testJsonModelInfersLikeTrainedModel() throws Exception {
		StringWriter sw = new StringWriter();
		new TopicHierarchyJsonWriter<String>().write(hierarchy, sw);
		assertInfersLikeLiveModel(new TopicHierarchyJsonReader().read(new StringReader(sw.toString())));

		File file = File.createTempFile("tg-model", ".json.gz");
		try {
			new TopicHierarchyJsonWriter<String>().write(hierarchy, file);
			assertInfersLikeLiveModel(new TopicHierarchyJsonReader().read(file));
		} finally {
			file.delete();
		}
	}

	private void assertInfersLikeLiveModel(TopicHierarchy<String> reloaded) {
		assertNotSame(hierarchy, reloaded);
		assertNotSame(hierarchy.getRoot(), reloaded.getRoot());
		MapNodeTGSolution<String> model = new MapNodeTGSolution<String>(reloaded);
		// The reloaded model brings its own vocabulary, which must match the training one.
		assertEquals(train.getVocab(), model.getVocab());

		TGPerplexityCalculator<String> calc = new TGPerplexityCalculator<String>();
		calc.init();
		for (int n : TOPIC_COUNTS) {
			model.setNumberOfTopics(n);
			// Same grouping of the words into topics.
			assertEquals("word topics at " + n, liveWordTopics.get(n), wordTopics(model));
			assertEquals(n, wordTopics(model).size());
			// Inference on unseen documents.
			calc.setSolution(model);
			assertEquals("perplexity at " + n, livePerplexity.get(n), calc.computePerplexity(test), 1e-9);
		}

		// With as many topics as themes, every unseen document is dominated by the topic of its theme.
		model.setNumberOfTopics(THEMES);
		for (Document<String> d : test.getDocuments()) {
			int theme = d.getIndex() / (test.getDocuments().size() / THEMES);
			int expected = model.getTopicForWord(model.getVocab().getIndex("t" + theme + "w0"));
			assertEquals("document " + d.getIndex(), expected, dominantTopic(model, d));
		}
	}

	private static int dominantTopic(MapNodeTGSolution<String> model, Document<String> d) {
		Map<Integer, Integer> counts = new HashMap<Integer, Integer>();
		Vocab<String> docVocab = d.getProvider().getVocab();
		gnu.trove.iterator.TIntIterator it = d.getWordIndices().iterator();
		while (it.hasNext()) {
			int w = it.next();
			int topic = model.getTopicForWord(model.getVocab().getIndex(docVocab.getWord(w)));
			Integer c = counts.get(topic);
			counts.put(topic, (c == null ? 0 : c) + d.getWordFrequency(w));
		}
		int best = -1;
		int bestCount = -1;
		for (Map.Entry<Integer, Integer> e : counts.entrySet()) {
			if (e.getValue() > bestCount) {
				best = e.getKey();
				bestCount = e.getValue();
			}
		}
		return best;
	}
}
