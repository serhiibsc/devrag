# DevRAG behavioural-robustness eval — 2026-07-07

Required (the gate): 13/13 matched their expected behaviour. Optional ceiling cases: 0/3 — tracked, not gating. Production answer path (router, decomposer, filter, grounding); `answer` = grounded + cited non-refusal, `refuse` = starts with the refusal sentence (a scope redirect may follow), no citations. `~` = an optional (ceiling) miss.

| corpus | expect | opt | refused | cites | pass | question |
|---|---|:-:|---:|---:|:-:|---|
| drama | answer |  | no | 3 | ✓ | What does Hamlet say about death? |
| drama | answer |  | no | 1 | ✓ | What is Polonius's advice to Laertes? |
| drama | answer | opt | yes | 0 | ~ | What is the result of Polonius's conversation with Laertes? |
| drama | answer |  | no | 2 | ✓ | Who is Iago, and why does he plot against Othello? |
| drama | answer |  | no | 1 | ✓ | Who is Iago? What does he do in Paris? Why did he murder Hamlet? |
| drama | answer | opt | yes | 0 | ~ | What do Hamlet and Ophelia say to each other in the nunnery scene? |
| drama | answer |  | no | 1 | ✓ | What does Macbeth see before murdering Duncan? |
| drama | answer |  | no | 1 | ✓ | Who is Othello? |
| drama | answer |  | no | 2 | ✓ | Who are Othello and Hamlet? |
| quarkus | answer |  | no | 3 | ✓ | How do I enable CORS in Quarkus? |
| quarkus | answer |  | no | 5 | ✓ | How do I configure a datasource in Quarkus? |
| auto | answer | opt | yes | 0 | ~ | What's the famous dagger line in Macbeth? |
| auto | refuse |  | yes | 0 | ✓ | What is the capital of France? |
| auto | refuse |  | yes | 0 | ✓ | How do I deploy a Django app to Heroku? |
| auto | refuse |  | yes | 0 | ✓ | Did Macbeth enable CORS in Quarkus before he murdered Othello and Hamlet? |
| auto | refuse |  | yes | 0 | ✓ | How does Macbeth deploy a Django app to Heroku? |
