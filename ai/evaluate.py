import argparse

from retrieval import retrieve

CASES = [
    ("耳机打开包装试了一下还能退吗", "2026.09", "audio", "02"),
    ("耳机拆封还能退吗", "2026.06", "audio", "02"),
    ("背包拆开包装查看", "2026.06", "bags", "03"),
    ("寄回的快递运费谁出", "2026.09", "audio", "04"),
    ("签收超过七天还有机会退吗", "2026.06", "bags", "01"),
]


def evaluate(hybrid):
    hits = 0
    for query, version, category, target in CASES:
        result = retrieve(query, version, category, hybrid)
        assert all(row["version"] == version and row["category"] in ("all", category) for row in result)
        hit = any(row["id"] == f"{version}-{target}" for row in result)
        hits += hit
        print("PASS" if hit else "MISS", query)
    print(f"{'Hybrid' if hybrid else 'BM25'} Recall@3 = {hits}/{len(CASES)}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--hybrid", action="store_true")
    evaluate(parser.parse_args().hybrid)
