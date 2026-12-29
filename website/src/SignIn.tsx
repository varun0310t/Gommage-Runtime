import { type ActionFunctionArgs, Form, redirect, useActionData, useLoaderData, useLocation, useNavigation, useSearchParams } from 'react-router'
import { Header, useTitle } from './parts.tsx'
import { get, post, Refused, type WhoIsLooking } from './server.ts'

/** The names are those that the API puts behind ?problem= when someone comes back from GitHub, and key. */
const PROBLEMS: Record<string, string> = {
  key: 'That key does not work. It may have been revoked, or not copied in full.',
  'not-listed': "Your GitHub name is not on this server's list. Ask whoever runs it to add you.",
  cancelled: 'You cancelled on GitHub, so you are not signed in.',
  other: 'Something went wrong while signing you in. Try again in a moment.',
}

export async function whoIsLooking() {
  const who = await get<WhoIsLooking>('/website/visitor')
  return who.visitor ? redirect('/') : who
}

/** With a key. For GitHub the browser itself goes there and back, to the start page. */
export async function signIn({ request }: ActionFunctionArgs) {
  const key = String((await request.formData()).get('key'))
  try {
    await post('/website/sign-in', new URLSearchParams({ key }))
    return redirect('/')
  } catch (e) {
    return e instanceof Refused && e.status === 401 ? 'key' : 'other'
  }
}

export function SignIn() {
  const { gitHub } = useLoaderData() as WhoIsLooking
  const [asked] = useSearchParams()
  const failed = useActionData() as string | undefined
  const problem = failed ?? asked.get('problem')
  const attempt = useLocation().key
  const busy = useNavigation().state !== 'idle'
  useTitle('Sign in')

  return (
    <div className="front">
      <Header />
      <main>
        <h1>Runs the code that AI agents write, each program in a container that is thrown away afterwards.</h1>
        {problem && <p id="problem" className="bad" role="alert">{PROBLEMS[problem] ?? PROBLEMS.other}</p>}
        {gitHub && <p><a className="button" href="/oauth2/authorization/github">Continue with GitHub</a></p>}
        <Form className="field" method="post" action="/sign-in">
          <label htmlFor="key">
            {gitHub ? 'Or with an API key, to see what its account has run' : 'Sign in with an API key'}
          </label>
          {/* Empty again after a key that did not work: nobody can see what is wrong with it. */}
          <input key={attempt} id="key" name="key" type="password" autoComplete="current-password" required
            autoFocus={failed !== undefined} aria-invalid={problem === 'key' || undefined}
            aria-describedby={problem === 'key' ? 'problem' : undefined} />{' '}
          <button disabled={busy}>Sign in</button>
        </Form>
      </main>
    </div>
  )
}
