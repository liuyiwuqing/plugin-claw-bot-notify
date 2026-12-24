import { axiosInstance } from '@halo-dev/api-client'

const BASE = '/apis/console.api.clawbot.xhhao.com/v1alpha1/cs/sessions'

export interface ChatSessionRow {
  name: string
  code: string
  state: 'OPEN' | 'AWAITING_AGENT' | 'AWAITING_VISITOR' | 'CLOSED'
  visitorType: 'ANONYMOUS' | 'USER'
  username?: string
  displayName?: string
  hasEmail: boolean
  entryUrl?: string
  lastMessageAt?: string
  lastMessageSeq: number
  unreadForAgent: number
  createdAt?: string
}

export interface ChatMessageRow {
  seq: number
  role: 'VISITOR' | 'AGENT' | 'SYSTEM'
  text: string
  createdAt?: string
  state: string
  actor?: string
}

export interface SessionPage {
  items: ChatSessionRow[]
  total: number
  page: number
  size: number
}

export interface SessionDetail {
  session: ChatSessionRow
  messages: ChatMessageRow[]
  agentName: string
}

export const customerServiceApi = {
  async list(state: string, page: number, size: number): Promise<SessionPage> {
    const { data } = await axiosInstance.get<SessionPage>(BASE, {
      params: { page, size, ...(state ? { state } : {}) },
    })
    return data
  },

  async detail(name: string): Promise<SessionDetail> {
    const { data } = await axiosInstance.get<SessionDetail>(`${BASE}/${name}`)
    return data
  },

  async reply(name: string, text: string, clientMessageId: string): Promise<SessionDetail> {
    const { data } = await axiosInstance.post<SessionDetail>(`${BASE}/${name}/messages`, {
      text,
      clientMessageId,
    })
    return data
  },

  async close(name: string): Promise<ChatSessionRow> {
    const { data } = await axiosInstance.post<ChatSessionRow>(`${BASE}/${name}/close`)
    return data
  },
}

export const stateLabels: Record<string, string> = {
  OPEN: '新会话',
  AWAITING_AGENT: '待客服回复',
  AWAITING_VISITOR: '待访客回复',
  CLOSED: '已关闭',
}

export function visitorLabel(row: ChatSessionRow): string {
  if (row.visitorType === 'USER') return row.username ? `已登录 · ${row.username}` : '已登录'
  return row.hasEmail ? '访客 · 有邮箱' : '访客'
}

export function formatTime(value?: string): string {
  if (!value) return '—'
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? '—' : date.toLocaleString('zh-CN', { hour12: false })
}
