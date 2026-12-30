import json
import os
import re
from functools import lru_cache
from pathlib import Path

from rank_bm25 import BM25Okapi

POLICIES = json.loads(Path(__file__).with_name("policies.json").read_text(encoding="utf-8"))


def tokens(text: str) -> list[str]:
    return re.findall(r"[a-z0-9]+|[\u4e00-\u9fff]", text.lower()) + [
        pair for group in re.findall(r"[\u4e00-\u9fff]+", text)
        for pair in (group[i:i+2] for i in range(len(group) - 1))
    ]


def searchable(row: dict) -> str:
    return f"{row['title']} {row['keywords']} {row['text']}"


@lru_cache
def lexical_index(version: str, category: str):
    rows = [p for p in POLICIES if p["version"] == version]
    return [p for p in rows if p["category"] in ("all", category)], BM25Okapi(
        [tokens(searchable(p)) for p in rows]
    ) if rows else None, rows


@lru_cache(maxsize=1)
def dense_index():
    from qdrant_client import QdrantClient, models
    from sentence_transformers import CrossEncoder, SentenceTransformer

    encoder = SentenceTransformer(os.getenv("BGE_MODEL", "BAAI/bge-small-zh-v1.5"))
    reranker = CrossEncoder(os.getenv("BGE_RERANKER", "BAAI/bge-reranker-base"))
    url = os.getenv("QDRANT_URL")
    client = QdrantClient(url=url) if url else QdrantClient(":memory:")
    vectors = encoder.encode([searchable(p) for p in POLICIES], normalize_embeddings=True)
    import hashlib
    fingerprint = hashlib.sha256(json.dumps(POLICIES, sort_keys=True).encode()).hexdigest()[:12]
    name = f"aftercare_{fingerprint}_{vectors.shape[1]}"
    if not client.collection_exists(name):
        client.create_collection(name, vectors_config=models.VectorParams(
            size=vectors.shape[1], distance=models.Distance.COSINE
        ))
    client.upsert(name, [
        models.PointStruct(id=i, vector=vector.tolist(), payload=policy)
        for i, (policy, vector) in enumerate(zip(POLICIES, vectors))
    ])
    return client, encoder, reranker, name


def retrieve(query: str, version: str, category: str, hybrid: bool = False) -> list[dict]:
    eligible, index, rows = lexical_index(version, category)
    if not eligible or index is None:
        return []
    by_id = {row["id"]: row for row in eligible}
    query_tokens = tokens(query)
    scores = index.get_scores(query_tokens)
    keyword = [rows[i]["id"] for i in sorted(range(len(rows)), key=lambda i: -scores[i])
               if rows[i]["id"] in by_id and set(query_tokens).intersection(tokens(searchable(rows[i])))]
    if not hybrid:
        return [by_id[key] for key in keyword[:3]]

    from qdrant_client import models
    client, encoder, reranker, name = dense_index()
    vector = encoder.encode("为这个句子生成表示以用于检索相关文章：" + query, normalize_embeddings=True)
    dense = client.query_points(name, query=vector.tolist(), limit=6, query_filter=models.Filter(must=[
        models.FieldCondition(key="version", match=models.MatchValue(value=version)),
        models.FieldCondition(key="category", match=models.MatchAny(any=["all", category])),
    ])).points
    fused: dict[str, float] = {}
    for ranking in (keyword, [point.payload["id"] for point in dense]):
        for rank, key in enumerate(ranking, 1):
            fused[key] = fused.get(key, 0) + 1 / (60 + rank)
    candidates = sorted(fused, key=fused.__getitem__, reverse=True)[:6]
    if not candidates:
        return []
    scores = reranker.predict([(query, searchable(by_id[key])) for key in candidates])
    ranked = sorted(zip(candidates, scores), key=lambda item: -item[1])
    return [by_id[key] for key, _ in ranked[:3]]
