import { StrictMode, useEffect, useRef } from 'react'
import { createRoot } from 'react-dom/client'
import { createBrowserRouter, type LoaderFunctionArgs, Outlet, redirect, ScrollRestoration, useLoaderData, useLocation } from 'react-router'
import { RouterProvider } from 'react-router/dom'
import { changeKeys, Keys, loadKeys } from './Keys.tsx'
import { loadJob, OneJob } from './OneJob.tsx'
import { Header } from './parts.tsx'
import { Problem } from './Problem.tsx'
import { get, post, type Visitor, type WhoIsLooking } from './server.ts'
import { SignIn, signIn, whoIsLooking } from './SignIn.tsx'
import './style.css'
import { loadWork, Work } from './Work.tsx'

/** Does what browsers do for a page that they load themselves: start at the top, and tell screen readers. */
function AnyPage() {
  const { pathname } = useLocation()
  const shown = useRef(pathname)
  useEffect(() => {
    if (shown.current === pathname) return
    shown.current = pathname
    const heading = document.querySelector('h1')
    if (heading) heading.tabIndex = -1
    heading?.focus({ preventScroll: true })
  }, [pathname])
  return <><Outlet /><ScrollRestoration /></>
}

/** For every page but the sign-in page. A link to a job still leads there after the sign-in. */
async function needsSignIn({ url }: LoaderFunctionArgs) {
  const { visitor } = await get<WhoIsLooking>('/website/visitor')
  if (!visitor) {
    if (url.pathname.startsWith('/jobs/')) sessionStorage.setItem('wanted', url.pathname)
    return redirect('/sign-in')
  }
  const wanted = sessionStorage.getItem('wanted')
  sessionStorage.removeItem('wanted')
  return wanted && wanted !== url.pathname ? redirect(wanted) : visitor
}

function SignedIn() {
  const visitor = useLoaderData() as Visitor
  return (
    <>
      <Header visitor={visitor} />
      <Outlet context={visitor} />
    </>
  )
}

async function signOut() {
  await post('/website/sign-out')
  return redirect('/sign-in')
}

/**
 * The addresses of the pages. A loader gets what a page shows before the page appears, as a
 * @GetMapping would, and an action does what its form asks for, as a @PostMapping would.
 * The API has to know each address too, see PagesController.
 */
const router = createBrowserRouter([
  {
    element: <AnyPage />,
    hydrateFallbackElement: <p className="faded late" role="status">Loading…</p>,
    children: [{
      errorElement: <Problem />,
      children: [
        { path: '/sign-in', element: <SignIn />, loader: whoIsLooking, action: signIn },
        { path: '/sign-out', action: signOut },
        {
          element: <SignedIn />,
          loader: needsSignIn,
          children: [
            { path: '/', element: <Work />, loader: loadWork },
            { path: '/jobs/:id', element: <OneJob />, loader: loadJob },
            { path: '/keys', element: <Keys />, loader: loadKeys, action: changeKeys },
          ],
        },
      ],
    }],
  },
])

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    {/* As a transition, a button would be switched off a moment too late, and take a double click for two. */}
    <RouterProvider router={router} useTransitions={false} />
  </StrictMode>,
)
