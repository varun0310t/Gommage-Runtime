import { isRouteErrorResponse, Link, useRouteError } from 'react-router'
import { Header, useRefresh, useTitle } from './parts.tsx'
import { Refused } from './server.ts'

/** In place of a page that could not be loaded or shown. */
export function Problem() {
  const error = useRouteError()
  const status = error instanceof Refused || isRouteErrorResponse(error) ? error.status : 500
  const notThere = status === 400 || status === 404
  const notAllowed = status === 403
  useTitle('Error')
  // So the page comes back by itself when the server does.
  useRefresh(!notThere && !notAllowed)

  return (
    <>
      <Header />
      <main>
        {notThere ? (
          <>
            <h1>Nothing here</h1>
            <p>This page does not exist, or it belongs to another account.</p>
          </>
        ) : notAllowed ? (
          <>
            <h1>Not allowed</h1>
            <p>If you signed in with a key, you can look at the work, but not at the keys. If not, reload the page and try
              again.</p>
          </>
        ) : (
          <>
            <h1>That did not work</h1>
            <p>Try again in a moment. If it keeps happening, the server's log says why.</p>
          </>
        )}
        <p><Link to="/">To your agents' work</Link></p>
      </main>
    </>
  )
}
