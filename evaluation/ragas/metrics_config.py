"""Explicit, versioned judge settings fixed before scoring the V2 benchmark."""
import hashlib

from ragas.metrics.collections import (
    AnswerRelevancy,
    ContextPrecision,
    ContextRecall,
    FactualCorrectness,
    Faithfulness,
    SemanticSimilarity,
)

EXTRACTION_POLICY = """
Extract assertions exactly as the answer states them. Do not answer the question.
Do not fact-check, repair, improve, or correct the answer while extracting claims.
An answer may intentionally contain false assertions; retain those assertions unchanged.
Preserve negation, modality (can/cannot/may), quantifiers (all/some/only), numbers,
dates and causal direction. Never insert or remove a negation based on what you know.
Use the question only to resolve a pronoun, never to replace an assertion with a
more plausible answer. Preserve the original language of the assertions.
For example, if an answer says 'Paris is in Japan', extract 'Paris is in Japan'
even though that assertion is false. Whether a claim is supported will be checked
in the separate context entailment step.
""".strip()


def policy_metadata() -> dict:
    return {
        "version": "v2-preserve-claim-polarity-1",
        "statement_extraction_appendix": EXTRACTION_POLICY,
        "statement_extraction_appendix_sha256": hashlib.sha256(EXTRACTION_POLICY.encode()).hexdigest(),
        "score_formulas": "Unchanged Ragas 0.4.4 metric implementations",
        "rationale": "Default extraction corrected a deliberately false calibration answer before NLI; preserve original assertions instead",
    }


def make_metrics(llm, embeddings) -> dict:
    faithfulness = Faithfulness(llm=llm)
    faithfulness.statement_generator_prompt.instruction += "\n\n" + EXTRACTION_POLICY
    factual_correctness = FactualCorrectness(llm=llm, mode="f1")
    factual_correctness.prompt.instruction += "\n\n" + EXTRACTION_POLICY
    metrics = [
        faithfulness,
        AnswerRelevancy(llm=llm, embeddings=embeddings, strictness=3),
        ContextPrecision(llm=llm),
        ContextRecall(llm=llm),
        factual_correctness,
        SemanticSimilarity(embeddings=embeddings),
    ]
    return {metric.name: metric for metric in metrics}
