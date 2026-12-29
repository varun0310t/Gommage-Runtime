import { type ActionFunctionArgs, Form, useActionData, useLoaderData, useNavigation } from 'react-router'
import { focus, Time, useTitle } from './parts.tsx'
import { get, type Key, type NewKey, post, Refused } from './server.ts'

export function loadKeys() {
  return get<Key[]>('/website/keys')
}

/** Afterwards the list is loaded again by itself. */
export async function changeKeys({ request }: ActionFunctionArgs): Promise<{ made?: NewKey; problem?: string }> {
  const form = await request.formData()
  const revoke = form.get('revoke')
  if (revoke) {
    await post(`/website/keys/${encodeURIComponent(String(revoke))}/revoke`)
    return {}
  }
  try {
    return { made: await (await post('/website/keys', { name: form.get('name') })).json() }
  } catch (e) {
    if (e instanceof Refused && e.status === 400) return { problem: e.message }
    throw e
  }
}

export function Keys() {
  const keys = useLoaderData() as Key[]
  // Only here, so a new key is gone with the next click or reload.
  const { made, problem } = useActionData<typeof changeKeys>() ?? {}
  // A second click would try to make the same key again, and hide the first one behind an error.
  const busy = useNavigation().state !== 'idle'
  useTitle('Keys')

  return (
    <main>
      <h1>Keys</h1>
      <p>An agent needs a key to run code in your account. Give each agent its own: then you see which one did what,
        and can revoke one without stopping the others.</p>

      {made && (
        <section className="new" key={made.key} ref={focus} tabIndex={-1} aria-labelledby="new">
          <h2 id="new">The key {made.name} is ready</h2>
          <p>Copy it now. It is not shown again.</p>
          <pre tabIndex={0}>{made.key}</pre>
          <p>Or give it to Claude Code with this command:</p>
          <pre tabIndex={0}>
            {`claude mcp add --transport http gommage ${location.origin}/mcp --header "Authorization: Bearer ${made.key}"`}
          </pre>
        </section>
      )}

      {problem && <p id="problem" className="bad" role="alert">{problem}</p>}
      <Form className="field" method="post" action="/keys">
        <label htmlFor="name">Name of a new key, such as claude-code</label>
        {/* Empty again after a new key. After a problem the name stays, to be corrected. */}
        <input key={made?.key} id="name" name="name" maxLength={64} autoComplete="off" required
          aria-invalid={problem ? true : undefined} aria-describedby={problem ? 'problem' : undefined} />{' '}
        <button disabled={busy}>Make key</button>
      </Form>

      {keys.length > 0 && (
        <table className="keys">
          <thead>
            <tr><th>Name</th><th>Made</th><th>Revoked</th></tr>
          </thead>
          <tbody>{keys.map(key => <KeyRow key={key.name} apiKey={key} busy={busy} />)}</tbody>
        </table>
      )}
    </main>
  )
}

function KeyRow({ apiKey: { name, createdAt, revokedAt }, busy }: { apiKey: Key; busy: boolean }) {
  return (
    <tr className={revokedAt ? 'over' : undefined}>
      <td>{name}</td>
      <td><Time at={createdAt} /></td>
      <td>
        {revokedAt ? <Time at={revokedAt} /> : (
          <details>
            <summary>Revoke</summary>
            <Form method="post" action="/keys">
              <p>What uses this key stops working at once. This cannot be undone.</p>
              <button name="revoke" value={name} disabled={busy}>Revoke {name}</button>
            </Form>
          </details>
        )}
      </td>
    </tr>
  )
}
