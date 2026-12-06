---
name: web-apify-decisions
description: Search and fetch the web using Free Monid + DuckDuckGo combination, run Apify actors/datasets, and query JEV or DREX decision models.
---

# Web Search, Fetch, Apify & JEV/DREX Skill

## Combined Free Web Search & Fetch (`nanomuse-web`)
- Search the web (combines Free Monid TinyFish + Keyless DuckDuckGo automatically):
  `nanomuse-web search "latest android kotlin compose tips" --limit 8`
- Fetch clean page text / Markdown (Monid Free Markdown with automatic Keyless HTTP fallback):
  `nanomuse-web fetch https://example.com/article --max_chars 16000`

## Apify Actors & Datasets (`nanomuse-apify`)
Requires an Apify API token configured in **Settings → Integrations & Failover**.
- List your actors or search the Apify Store:
  `nanomuse-apify list`
  `nanomuse-apify list --search "google search" --limit 10`
- Run any Apify actor synchronously and get dataset items:
  `nanomuse-apify run apify/rag-web-browser --input '{"query":"example"}'`
- Fetch items from an existing dataset:
  `nanomuse-apify dataset <dataset-id> --limit 50`

## JEV / DREX Decision Engine (`nanomuse-decide`)
Requires JEV or DREX selected in **Settings → Integrations & Failover** (customizable base URL).
- Check active decision provider:
  `nanomuse-decide status`
- Ask a structured SystemOne multiple-choice decision:
  `nanomuse-decide ask "Is this command safe to execute?" --choices "allow,deny"`
