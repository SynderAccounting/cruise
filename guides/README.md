# Cruise guides

Start at the top and stop when you have what you need.

| Guide | Read it when | Time |
|---|---|---|
| [Install](install.md) | You want Cruise running on your machine or a server. | 10 minutes |
| [Getting started](getting-started.md) | Cruise is running and you want your first task to reach a pull request. | 20 minutes |
| [User guide](../cruise-ui/src/features/delivery/delivery-guide.md) | You work with Cruise every day and want every page, button and setting explained. The portal shows the same text under **How to use** on the Delivery page. | reference |
| [Command line](../cruise-cli/README.md) | You would rather drive tasks from a terminal or a script. | 5 minutes |
| [Session sandbox](../docker/session-sandbox.md) | You run Cruise for several teams and want each agent session confined to its own project. | reference |

## The words Cruise uses

- **Organization** — a team or company. It owns the connections (GitHub, Jira, AI engines), the people and the
  projects.
- **Project** — a product the team works on: its repositories, its task list and its settings.
- **Task** — one piece of work, from a Jira issue, a GitHub issue, or written in Cruise itself.
- **Phase** — one step of a task: Research, Design, Plan, Implement, Review, and optionally QA. Each phase is an AI
  agent session that writes a document or code.
- **Approval** — a person's decision after each phase: accept it and go on, or send it back with feedback.
