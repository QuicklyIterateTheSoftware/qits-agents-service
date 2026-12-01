-- qits-agents, the Claude Code plugins an agent's declaration says it runs without (qits-2967,
-- AgentDeclaration.disabledPlugins), as `<plugin>@<marketplace>` ids sorted by code point. Copied by
-- the roster reconcile with the rest of the declaration and served on `launch`, where the runtime
-- renders each as false in the session's enabledPlugins. Empty for every agent declared before.

alter table agent add column disabled_plugins text[] not null default '{}';
