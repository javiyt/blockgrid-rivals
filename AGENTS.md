# Work guide for the AI

Implement a single task per session. Start with T01 and use the order of docs/PLAN.md unless instructed otherwise. The Txx IDs are stable. The GitHub number can be different.

## When starting

1. Read the indicated issue, this file, docs/RULES.md, docs/ARCHITECTURE.md and only the corresponding sheet in docs/tasks. Review later changes in the issue before applying the initial sheet.
2. Inspect the base branch, the tree state and the related tests. Check that the dependencies are integrated into the code. If one is missing, identify what is missing. Respect others' changes.
3. State in three lines the observable outcome, the expected files and the main risk. Continue with the implementation. One branch and one PR per task if you work with GitHub and have authorization. Use a name like feat/t04-placement.

## When implementing

- Code and API names in English. Conversation, documentation, application texts and reports in Spanish. Use UTF-8.
- Write first a behavior or regression test when applicable. Use reproducible data. Do not change the rules to make a test pass.
- Respect the boundaries between the engine and Android. For T29–T40 read docs/DUELS.md. Only Duel may use local connectivity. Avoid external services, advertising SDKs, telemetry and scope changes. Use only original resources or those with documented permission.
- Do not hide errors with disabled tests. If the SDK is missing, continue with what you can verify and point out the exact blocker. Do not claim that a check passed without running it.

## When finishing

Run the commands of the sheet and the affected regressions. Review the diff, the untracked files and the criteria one by one. Update the usage documentation if a command changes. For UI changes include a reproducible manual journey. Do not publish, merge nor close issues without authorization. Do not start another task in the same session.

Deliver a summary that the next agent can read without the previous chat.

- ID, outcome and key files.
- Criteria met and pending with evidence.
- Exact commands, result and environment. Distinguish failure and test not run.
- How to test it on the phone, if applicable.
- Risks, blockers and the next unlocked task.
