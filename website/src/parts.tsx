import { useEffect } from 'react'
import { Form, Link, NavLink, useNavigation, useRevalidator } from 'react-router'
import type { Visitor } from './server.ts'
import { ago, exactly } from './words.ts'

/** What several pages have in common. */

/** The top of a page. Without a visitor it is only the name. */
export function Header({ visitor }: { visitor?: Visitor }) {
  return (
    <header>
      <Link className="name" to="/"><span>gommage</span><img src="/icon.svg" alt="" /></Link>
      {visitor?.managesKeys && (
        <nav>
          <NavLink to="/" end>Work</NavLink>
          <NavLink to="/keys">Keys</NavLink>
        </nav>
      )}
      {visitor && (
        <Form action="/sign-out" method="post">
          <span>{visitor.accountName}{visitor.keyName && `, with the key ${visitor.keyName}`}</span>
          <button className="link">Sign out</button>
        </Form>
      )}
    </header>
  )
}

/** "5 min ago". Pointing at it shows the exact time. */
export function Time({ at }: { at: string }) {
  return <time dateTime={at} title={exactly(at)}>{ago(at)}</time>
}

/** For something new on the page: it scrolls into view, and a screen reader reads it out. */
export function focus(part: HTMLElement | null) {
  part?.focus()
}

/** In the browser's tab. */
export function useTitle(title: string) {
  useEffect(() => {
    document.title = `${title} - Gommage`
  }, [title])
}

/** Loads what the page shows again every few seconds, but not while nobody sees it. */
export function useRefresh(needed = true) {
  const { revalidate, state } = useRevalidator()
  // A link that was clicked goes first.
  const idle = useNavigation().state === 'idle' && state === 'idle'
  useEffect(() => {
    if (!needed || !idle) return
    const timer = setInterval(() => document.hidden || revalidate(), 3000)
    return () => clearInterval(timer)
  }, [needed, idle, revalidate])
}
