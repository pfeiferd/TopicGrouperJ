package org.hhn.topicgrouper.lda.impl;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.Arrays;
import java.util.Random;

import junit.framework.TestCase;

import org.hhn.topicgrouper.doc.Document;
import org.hhn.topicgrouper.doc.impl.DefaultDocumentProvider;
import org.hhn.topicgrouper.doc.impl.DefaultVocab;
import org.hhn.topicgrouper.validation.PerplexityCalculatorLeftToRight;

/**
 * Proves that a trained LDA model survives Java object serialization and gives
 * the same inference results (parameters, perplexity and fold-in of unseen
 * documents) after reloading.
 */
public class LDASerializationTest extends TestCase {
	private static void fill(DefaultDocumentProvider<String> p, Random random, int docsPerTheme) {
		for (int theme = 0; theme < 2; theme++) {
			for (int i = 0; i < docsPerTheme; i++) {
				DefaultDocumentProvider<String>.DefaultDocument d = p.newDocument();
				for (int j = 0; j < 20; j++) {
					d.addWord("t" + theme + "w" + random.nextInt(10));
				}
			}
		}
	}

	@SuppressWarnings("unchecked")
	private static <X> X roundTrip(X o) throws Exception {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		ObjectOutputStream out = new ObjectOutputStream(bytes);
		out.writeObject(o);
		out.close();
		return (X) new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray())).readObject();
	}

	public void testReloadedModelInfersLikeTrainedModel() throws Exception {
		DefaultDocumentProvider<String> train = new DefaultDocumentProvider<String>();
		fill(train, new Random(1), 30);
		DefaultDocumentProvider<String> test = new DefaultDocumentProvider<String>(
				(DefaultVocab<String>) train.getVocab());
		fill(test, new Random(2), 4);
		assertEquals(20, train.getVocab().getNumberOfWords());

		LDAGibbsSampler<String> lda = new LDAGibbsSampler<String>(new Random(3), train, 2, 1, 0.1);
		lda.setAlphaBetaLog(System.out); // transient, must not break serialization
		lda.solve(50, 10, null);

		LDAGibbsSampler<String> reloaded = roundTrip(lda);
		assertNotSame(lda, reloaded);
		assertNull(reloaded.getAlphaBetaLog());
		assertEquals(lda.getVocab(), reloaded.getVocab());
		assertEquals(lda.getNTopics(), reloaded.getNTopics());
		assertEquals(lda.getNWords(), reloaded.getNWords());
		for (int t = 0; t < lda.getNTopics(); t++) {
			assertEquals(lda.getAlpha(t), reloaded.getAlpha(t), 0);
			assertEquals(lda.getTopicProb(t), reloaded.getTopicProb(t), 0);
			for (int w = 0; w < lda.getNWords(); w++) {
				assertEquals(lda.getPhi(t, w), reloaded.getPhi(t, w), 0);
			}
		}

		// Perplexity on unseen documents with identically seeded estimators.
		PerplexityCalculatorLeftToRight<String> a = new PerplexityCalculatorLeftToRight<String>(new Random(4),
				false, 10);
		a.setTopicModeler(lda);
		PerplexityCalculatorLeftToRight<String> b = new PerplexityCalculatorLeftToRight<String>(new Random(4),
				false, 10);
		b.setTopicModeler(reloaded);
		double p = a.computePerplexity(test);
		assertTrue(p > 1 && p < train.getVocab().getNumberOfWords());
		assertEquals(p, b.computePerplexity(test), 1e-9);

		// Fold-in of unseen documents: the sampler's random state is serialized too, so
		// both models draw the same topic assignments.
		for (Document<String> d : test.getDocuments()) {
			int[] x = lda.foldIn(20, d).getDTopicAssignmentCounts();
			int[] y = reloaded.foldIn(20, d).getDTopicAssignmentCounts();
			assertTrue("document " + d.getIndex(), Arrays.equals(x, y));
		}
	}
}
