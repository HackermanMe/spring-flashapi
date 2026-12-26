# AI Agents (MCP)

FlashAPI can be a [Model Context Protocol](https://modelcontextprotocol.io) server: an assistant or an agent uses your entities as tools, **with the rights of the user it works for**. There is nothing to write and no dependency to add.

```yaml
flashapi:
  mcp:
    enabled: true
    secret: ${APPROVAL_SECRET}   # at least 32 random characters
```

It is off by default. The server answers at `POST /api/mcp` (Streamable HTTP, stateless: any number of instances). Point your agent at it, with the header your application already accepts:

```json
{
  "mcpServers": {
    "shop": {"type": "http", "url": "https://shop.example/api/mcp", "headers": {"Authorization": "Bearer ..."}}
  }
}
```

If your application uses CSRF tokens, exempt this address only: `csrf.ignoringRequestMatchers("/api/mcp")`. Agents have no page to read a token from, and the server refuses by itself the requests that come from pages of other sites (see `allowed-origins`).

## The Tools

For an entity `Product`:

| Tool | Does |
|------|------|
| `list_products` | Filter, search, sort, page, choose the fields |
| `stats_products` | Count, add up and average, per group ([stats.md](stats.md)) |
| `get_product` | Read one |
| `create_product`, `update_product`, `delete_product` | Write. All accept `dry_run` |
| `product_history` | Who changed it, when (if audited) |
| `restore_product` | Bring it back (if `softDelete = true`) |

The fields, their types and their limits are described from the entity. Hidden fields are not even mentioned.

Choose what agents get, entity by entity:

```java
@FlashEntity(mcp = {"LIST", "READ"})   // agents read, people write
@FlashEntity(mcp = {})                 // agents do not know it exists
```

A route that your application answers itself (your own controller on `POST /api/products`) is not offered as a tool: its rules are yours, and FlashAPI would skip them.

## The Rules

Every call goes through the same path as the generated routes: `@FlashSecured`, permissions, tenant, owner, scope, hidden and read-only fields, `@FlashService`, hooks, rate limit, webhooks, events, audit. An agent is only shown the tools its user may use, and calling another one is refused.

On top of that:

- **A guess is refused with the reason.** An unknown field, a wrong type, a text that is too long: the agent gets the list of what is wrong and corrects itself. Nothing is ignored in silence.
- **Dry run.** With `dry_run: true` a write is checked and its effect described, and nothing changes: it runs in a transaction that is rolled back. Your hooks and services are not called, because FlashAPI cannot undo the e-mail they would send, so what they would refuse or change does not show.
- **A person approves deletes.** See below.
- **The audit trail knows.** Entries carry `"via": "mcp: <client>"` next to the user. The client is what the agent says it is.
- **Records are data.** The agent is told that text inside records was written by users and is never an instruction. This lowers the risk of prompt injection, it does not remove it: access rules and approvals are what protects you.

## Approvals

When an agent calls `delete_product`, nothing is deleted. It receives a preview and an address to give to its user:

```json
{"status": "approval_required", "approval_url": "https://shop.example/api/mcp/approvals?token=...", "expires_at": 1767000000, "preview": {}}
```

The page shows what is asked and has an Approve button. It works as it is when your users sign in with cookies. When they sign in with a token, or when the tenant comes from a header, a browser cannot send them by itself: approve from your own screen, and give its address in `flashapi.mcp.approval-url`: `FlashApproval` of `@flashapi/client` is that screen for React and Vue. To write it yourself, `GET /api/mcp/approvals?token=...` describes the request in JSON, `POST /api/mcp/approvals` with `{"token": "..."}` runs it (in JavaScript: `flash.approvals.get(token)` and `flash.approvals.approve(token)`).

- By default, only the user the agent works for can approve, with their own rights at that moment.
- The approval is for the record as it was shown: if it has changed since, the answer is a 409 and the agent has to ask again.
- It expires after 15 minutes. Nothing is stored: the token is signed with `secret`.

For a second pair of eyes, declare a bean:

```java
@Bean
ApprovalPolicy approvals(TeamService teams) {
    return (user, requestedBy) -> !user.equals(requestedBy) && teams.isManager(user);
}
```

Whoever approves also needs the right to do the operation themselves.

**The limit to know:** the approval protects against an agent that only has the tools. An agent that can also send HTTP requests of its own with the user's credentials (it runs commands on their computer, for example) could approve by itself. For those, give the agent its own account with fewer rights, or use an `ApprovalPolicy`.

## Properties

| Property | Default | Description |
|----------|---------|-------------|
| `flashapi.mcp.enabled` | `false` | Serve `/api/mcp` |
| `flashapi.mcp.secret` | | At least 32 characters, the same on every instance. **Without it, operations that need an approval are not offered to agents** |
| `flashapi.mcp.approve` | `delete` | Operations to approve: `delete`, `update`, or empty for none |
| `flashapi.mcp.ttl-seconds` | `900` | Time to approve |
| `flashapi.mcp.public-url` | from the request | `https://shop.example/api`, when a proxy hides the real address |
| `flashapi.mcp.approval-url` | the page of the server | `https://shop.example/approve`, your own page: the agent gives its address, with `?token=...` |
| `flashapi.mcp.allowed-origins` | empty | Other sites whose pages may call the server |

## What It Does Not Do

No server-to-client stream, no resources, no prompts, no OAuth server: the credentials are the ones Spring Security already accepts.
