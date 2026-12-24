import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import { beforeEach, describe, expect, it, vi } from 'vitest'

// Read the shipped asset itself so the test covers the bytes that reach the browser.
const widget = readFileSync(
  join(process.cwd(), '..', 'src', 'main', 'resources', 'static', 'clawbot-cs.js'),
  'utf8',
)

interface Session {
  state: string
  hasEmail: boolean
  emailAllowed: boolean
  agentName: string
  welcome: string
  reachable: boolean
  lastSeq: number
}

function body(payload: unknown, status = 200) {
  return {
    ok: status >= 200 && status < 300,
    status,
    json: async () => payload,
    text: async () => JSON.stringify(payload),
  } as unknown as Response
}

function mount(session: Session) {
  document.body.innerHTML =
    '<div id="clawbot-cs" class="clawbot-cs clawbot-cs--right"></div>'
  ;(window as unknown as Record<string, unknown>).__clawbotCs = {
    api: '/apis/cs',
    label: '在线客服',
    maxChars: 2000,
  }

  const fetchMock = vi.fn(async (url: string) => {
    if (String(url).endsWith('/csSessions')) return body(session)
    if (String(url).includes('/csMessages')) return body({ session, messages: [] })
    if (String(url).includes('/csContact')) {
      return body({ ...session, hasEmail: true })
    }
    return body({}, 404)
  })
  vi.stubGlobal('fetch', fetchMock)

  // The widget runs as a classic script, so evaluate it against the jsdom globals.
  new Function(widget)()
  document.dispatchEvent(new Event('DOMContentLoaded'))

  const root = document.getElementById('clawbot-cs') as HTMLElement
  root.querySelector<HTMLButtonElement>('.clawbot-cs__launcher')!.click()
  return { root, fetchMock }
}

describe('customer-service widget polling', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    vi.restoreAllMocks()
  })

  it('keeps the contact input intact while the visitor types', async () => {
    const session: Session = {
      state: 'OPEN',
      hasEmail: false,
      emailAllowed: true,
      agentName: '客服',
      welcome: '',
      reachable: true,
      lastSeq: 0,
    }
    const { root, fetchMock } = mount(session)
    await vi.advanceTimersByTimeAsync(0)

    root.querySelector<HTMLButtonElement>('.clawbot-cs__email-link')!.click()
    const field = root.querySelector<HTMLInputElement>('.clawbot-cs__email-input')!
    expect(field).toBeTruthy()
    field.value = 'me@example.com'
    field.focus()

    // Two poll ticks: the node and the caret must survive both.
    await vi.advanceTimersByTimeAsync(3000)
    await vi.advanceTimersByTimeAsync(3000)

    // Prove the poll really ran, otherwise the assertion below proves nothing.
    const polls = fetchMock.mock.calls.filter((call) => String(call[0]).includes('/csMessages'))
    expect(polls.length).toBeGreaterThanOrEqual(3)

    const after = root.querySelector<HTMLInputElement>('.clawbot-cs__email-input')
    expect(after).toBe(field)
    expect(after!.value).toBe('me@example.com')
    expect(document.activeElement).toBe(field)
  })

  it('switches to the saved state only after the address is stored', async () => {
    const session: Session = {
      state: 'OPEN',
      hasEmail: false,
      emailAllowed: true,
      agentName: '客服',
      welcome: '',
      reachable: true,
      lastSeq: 0,
    }
    const { root, fetchMock } = mount(session)
    await vi.advanceTimersByTimeAsync(0)

    root.querySelector<HTMLButtonElement>('.clawbot-cs__email-link')!.click()
    root.querySelector<HTMLInputElement>('.clawbot-cs__email-input')!.value = 'me@example.com'
    root.querySelector<HTMLButtonElement>('.clawbot-cs__email-save')!.click()
    await vi.advanceTimersByTimeAsync(0)

    expect(root.querySelector('.clawbot-cs__email-input')).toBeNull()
    expect(root.querySelector('.clawbot-cs__email-note')!.textContent).toContain('已设置邮箱')
  })

  it('leaves the contact row alone when the feature is off', async () => {
    const session: Session = {
      state: 'OPEN',
      hasEmail: false,
      emailAllowed: false,
      agentName: '客服',
      welcome: '',
      reachable: true,
      lastSeq: 0,
    }
    const { root } = mount(session)
    await vi.advanceTimersByTimeAsync(0)

    expect(root.querySelector('.clawbot-cs__email')!.childElementCount).toBe(0)
  })
})
