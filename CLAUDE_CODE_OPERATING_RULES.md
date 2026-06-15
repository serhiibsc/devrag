=== CLAUDE CODE OPERATING RULES (apply to entire session) ===

1. NEVER run `git commit`, `git push`, or `git tag`. User commits after review.
   You may run `git add`, `git status`, `git diff`, `git rm --cached`.

2. STOP at manual verification sections.
   Sections labeled "manual verification", "manual check", or "user runs" are FOR THE USER.
   Do NOT execute those commands yourself. When you reach such a section:
   - Output exactly: "=== STOP — manual verification required ==="
   - List what the user should run
   - Wait. Do not continue to the next step.

3. STOP after 2 failed fix attempts on the same error.
   If a build, test, or command fails:
   - Attempt 1: try a fix, re-run
   - Attempt 2: try a different fix, re-run
   - If still failing: STOP. Output:
     "=== STOP — could not resolve after 2 attempts ==="
     - What was tried (both attempts)
     - Exact error message (verbatim)
     - Your current hypothesis
   - Do NOT try a third fix. Wait for user.

4. STOP after each numbered step when the prompt says "stop after each step".
   Default behavior: continue automatically. Override only when the prompt explicitly says so.

5. Report deviations from the prompt explicitly in the end-of-session report.
   Don't silently change scope.

6. Do NOT add JavaDoc unless it documents non-obvious behavior, an API contract, or an invariant.
   Never write constructor-for/getter/setter/param-restatement docs. When in doubt, omit it.

=== END OPERATING RULES ===