<script setup lang="ts">
import { computed, nextTick, onMounted, ref, useTemplateRef } from 'vue'
import { Toast, VButton, VLoading } from '@halo-dev/components'
import ClawBotModal from '@/components/ClawBotModal.vue'
import ClawBotShell from '@/components/ClawBotShell.vue'
import {
  customerServiceApi,
  formatTime,
  stateLabels,
  visitorLabel,
  type ChatSessionRow,
  type SessionDetail,
} from '@/api/customerService'

const filters = [
  { label: '全部', value: '' },
  { label: '待客服回复', value: 'AWAITING_AGENT' },
  { label: '待访客回复', value: 'AWAITING_VISITOR' },
  { label: '已关闭', value: 'CLOSED' },
]

const state = ref('')
const page = ref(1)
const size = 20
const loading = ref(false)
const rows = ref<ChatSessionRow[]>([])
const total = ref(0)
const failed = ref(false)

const detail = ref<SessionDetail | null>(null)
const thread = useTemplateRef<HTMLElement>('thread')
const detailVisible = ref(false)
const detailLoading = ref(false)
const closing = ref(false)
const replyText = ref('')
const replying = ref(false)

function newClientId() {
  return typeof crypto !== 'undefined' && crypto.randomUUID
    ? crypto.randomUUID()
    : `c-${Date.now()}-${Math.random().toString(16).slice(2, 10)}`
}

const pages = computed(() => Math.max(1, Math.ceil(total.value / size)))

async function load() {
  loading.value = true
  failed.value = false
  try {
    const result = await customerServiceApi.list(state.value, page.value, size)
    rows.value = result.items
    total.value = result.total
  } catch {
    failed.value = true
    rows.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
}

function selectState(value: string) {
  state.value = value
  page.value = 1
  load()
}

/**
 * Pin the transcript to its newest message.
 *
 * <p>The modal mounts into body one frame later than this component, so a single write can land
 * before the scroll container exists; retry a few frames until it sticks.
 */
function scrollToLatest() {
  let attempts = 0
  const apply = () => {
    const element = thread.value
    const settled = element && element.scrollHeight - element.clientHeight - element.scrollTop < 4
    if (element) element.scrollTop = element.scrollHeight
    if (settled || attempts >= 4) return
    attempts += 1
    requestAnimationFrame(apply)
  }
  void nextTick().then(apply)
}

async function openDetail(row: ChatSessionRow) {
  detailVisible.value = true
  detailLoading.value = true
  detail.value = null
  try {
    detail.value = await customerServiceApi.detail(row.name)
    scrollToLatest()
  } catch {
    Toast.error('会话详情加载失败')
    detailVisible.value = false
  } finally {
    detailLoading.value = false
  }
}

async function sendReply() {
  const text = replyText.value.trim()
  if (!detail.value || !text || replying.value) return
  replying.value = true
  try {
    detail.value = await customerServiceApi.reply(detail.value.session.name, text, newClientId())
    replyText.value = ''
    scrollToLatest()
    Toast.success('回复已送达访客')
    load()
  } catch (error) {
    Toast.error('回复失败，请稍后重试')
  } finally {
    replying.value = false
  }
}

async function closeSession() {
  if (!detail.value) return
  closing.value = true
  try {
    const updated = await customerServiceApi.close(detail.value.session.name)
    detail.value = { ...detail.value, session: updated }
    Toast.success('会话已关闭')
    load()
  } catch {
    Toast.error('关闭失败，请稍后重试')
  } finally {
    closing.value = false
  }
}

onMounted(load)
</script>

<template>
  <ClawBotShell
    section="customer-service"
    title="在线客服"
    description="访客在前台提交的咨询会转发到微信，在这里查看全部会话与对话记录。"
  >
    <template #actions>
      <VButton class="cb-button" :disabled="loading" @click="load()">刷新会话</VButton>
    </template>

    <div class="cs-filters" role="group" aria-label="会话筛选">
      <button
        v-for="item in filters"
        :key="item.value"
        type="button"
        class="cs-filter"
        :class="{ active: state === item.value }"
        @click="selectState(item.value)"
      >
        {{ item.label }}
      </button>
    </div>

    <VLoading v-if="loading" />

    <div v-else-if="failed" class="cs-empty">
      <p>会话列表加载失败。</p>
      <VButton class="cb-button" @click="load()">重试</VButton>
    </div>

    <div v-else-if="!rows.length" class="cs-empty">
      <p>当前筛选下没有会话。</p>
      <p class="cs-empty-hint">访客在前台点开客服并发消息后，会话会出现在这里。</p>
    </div>

    <table v-else class="cs-table">
      <thead>
        <tr>
          <th scope="col">会话</th>
          <th scope="col">身份</th>
          <th scope="col">来源页面</th>
          <th scope="col">最近消息</th>
          <th scope="col">未读</th>
          <th scope="col">状态</th>
          <th scope="col"><span class="cs-sr">操作</span></th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="row in rows" :key="row.name">
          <td><code class="cs-code">{{ row.code }}</code></td>
          <td>{{ visitorLabel(row) }}</td>
          <td class="cs-path" :title="row.entryUrl || ''">{{ row.entryUrl || '—' }}</td>
          <td>{{ formatTime(row.lastMessageAt) }}</td>
          <td>
            <span v-if="row.unreadForAgent > 0" class="cs-badge">{{ row.unreadForAgent }}</span>
            <span v-else>—</span>
          </td>
          <td>
            <span class="cs-state" :data-state="row.state">{{ stateLabels[row.state] || row.state }}</span>
          </td>
          <td class="cs-actions">
            <VButton class="cb-button" size="sm" @click="openDetail(row)">查看</VButton>
          </td>
        </tr>
      </tbody>
    </table>

    <div v-if="pages > 1" class="cs-pager">
      <VButton class="cb-button" size="sm" :disabled="page <= 1" @click="page--, load()"
        >上一页</VButton
      >
      <span>{{ page }} / {{ pages }}（共 {{ total }} 条）</span>
      <VButton class="cb-button" size="sm" :disabled="page >= pages" @click="page++, load()"
        >下一页</VButton
      >
    </div>

    <ClawBotModal
      v-if="detailVisible"
      :title="detail ? `会话 ${detail.session.code}` : '会话详情'"
      :width="760"
      @close="detailVisible = false"
    >
      <VLoading v-if="detailLoading" />
      <div v-else-if="detail" class="cs-detail">
        <dl class="cs-meta">
          <div><dt>身份</dt><dd>{{ visitorLabel(detail.session) }}</dd></div>
          <div><dt>客服</dt><dd>{{ detail.agentName }}</dd></div>
          <div><dt>来源</dt><dd>{{ detail.session.entryUrl || '—' }}</dd></div>
          <div><dt>状态</dt><dd>{{ stateLabels[detail.session.state] || detail.session.state }}</dd></div>
          <div><dt>创建</dt><dd>{{ formatTime(detail.session.createdAt) }}</dd></div>
        </dl>

        <div ref="thread" class="cs-thread">
          <div
            v-for="message in detail.messages"
            :key="message.seq"
            class="cs-bubble"
            :class="
              message.role === 'VISITOR'
                ? 'cs-bubble--visitor'
                : message.role === 'AGENT'
                  ? 'cs-bubble--agent'
                  : 'cs-bubble--system'
            "
          >
            <p class="cs-bubble-text">{{ message.text }}</p>
            <p class="cs-bubble-meta">
              {{
                message.role === 'VISITOR'
                  ? '访客'
                  : message.role === 'AGENT'
                    ? message.actor === 'ai'
                      ? 'AI 助手'
                      : message.actor
                        ? `客服 · ${message.actor}`
                        : '客服'
                    : '系统'
              }}
              · {{ formatTime(message.createdAt) }}
            </p>
          </div>
          <p v-if="!detail.messages.length" class="cs-empty-hint">这个会话还没有消息。</p>
        </div>

        <div v-if="detail.session.state !== 'CLOSED'" class="cs-reply">
          <textarea
            v-model="replyText"
            class="cs-reply-input"
            rows="3"
            placeholder="以当前管理员身份回复访客，回复后会同步到前台并触发邮件通知"
            @keydown.meta.enter.prevent="sendReply()"
            @keydown.ctrl.enter.prevent="sendReply()"
          ></textarea>
          <div class="cs-reply-actions">
            <span class="cs-note">访客刷新或停留页面 3 秒内可见。</span>
            <VButton
              class="cb-button cb-primary"
              type="secondary"
              :disabled="!replyText.trim() || replying"
              @click="sendReply()"
              >{{ replying ? '发送中…' : '发送回复' }}</VButton
            >
          </div>
        </div>
        <p v-else class="cs-note">会话已关闭，如需继续沟通请让访客重新发起咨询。</p>
      </div>

      <template #footer="{ close }">
        <div class="cs-detail-actions">
          <VButton
            v-if="detail && detail.session.state !== 'CLOSED'"
            class="cb-button cb-danger"
            :disabled="closing"
            @click="closeSession()"
            >{{ closing ? '处理中…' : '结束会话' }}</VButton
          >
          <VButton class="cb-button cb-primary cs-detail-close" type="secondary" @click="close"
            >关闭窗口</VButton
          >
        </div>
      </template>
    </ClawBotModal>
  </ClawBotShell>
</template>

<style scoped>
.cs-filters {
  display: flex;
  gap: 4px;
  width: fit-content;
  max-width: 100%;
  margin-bottom: 16px;
  padding: 4px;
  border-radius: 11px;
  background: var(--cb-hover);
}

.cs-filter {
  padding: 6px 14px;
  border: 0;
  border-radius: 8px;
  background: transparent;
  color: var(--cb-text-secondary);
  font: inherit;
  font-size: 13px;
  cursor: pointer;
}

.cs-filter.active {
  background: var(--base-white, #fff);
  color: var(--cb-text);
  box-shadow: 0 1px 3px rgba(0, 0, 0, 0.08);
}

.cs-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 13.5px;
}

.cs-table th {
  padding: 10px 12px;
  text-align: left;
  font-weight: 500;
  color: var(--cb-text-secondary);
  border-bottom: 1px solid var(--cb-border, rgba(0, 0, 0, 0.08));
}

.cs-table td {
  padding: 12px;
  border-bottom: 1px solid var(--cb-border, rgba(0, 0, 0, 0.06));
  vertical-align: middle;
}

.cs-code {
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 12.5px;
}

.cs-path {
  max-width: 220px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--cb-text-secondary);
}

.cs-badge {
  display: inline-block;
  min-width: 20px;
  padding: 1px 6px;
  border-radius: 999px;
  background: #07c160;
  color: #fff;
  font-size: 12px;
  text-align: center;
}

.cs-state[data-state='AWAITING_AGENT'] {
  color: #d4380d;
}

.cs-state[data-state='CLOSED'] {
  color: var(--cb-text-secondary);
}

.cs-actions {
  text-align: right;
}

.cs-pager {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-top: 16px;
  font-size: 13px;
  color: var(--cb-text-secondary);
}

.cs-empty {
  padding: 40px 0;
  text-align: center;
  color: var(--cb-text-secondary);
}

.cs-empty-hint {
  margin-top: 6px;
  font-size: 12.5px;
  color: var(--cb-text-tertiary, var(--cb-text-secondary));
}

.cs-meta {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(180px, 1fr));
  gap: 12px 24px;
  margin: 0 0 18px;
  padding: 14px 16px;
  border: 1px solid var(--cb-border);
  border-radius: 10px;
  background: var(--cb-subtle, #fafbfc);
  font-size: 13px;
}

.cs-meta div {
  display: flex;
  gap: 2px;
  min-width: 0;
}

.cs-meta dt {
  flex: none;
  color: var(--cb-text-secondary);
}

.cs-meta dt::after {
  content: '：';
}

.cs-meta dd {
  margin: 0;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.cs-thread {
  display: flex;
  flex-direction: column;
  gap: 10px;
  max-height: 46vh;
  overflow-y: auto;
  padding: 14px;
  border-radius: 10px;
  background: #fafbfc;
}

.cs-bubble {
  max-width: 82%;
  padding: 9px 12px;
  border-radius: 12px;
  font-size: 13.5px;
  white-space: pre-wrap;
  word-break: break-word;
}

/* In the console the reader is the agent, so the agent sits on the right like "me" in a chat. */
.cs-bubble--visitor {
  align-self: flex-start;
  background: #f2f3f5;
}

.cs-bubble--agent {
  align-self: flex-end;
  background: #07c160;
  color: #fff;
}

.cs-bubble--system {
  align-self: center;
  max-width: 100%;
  padding: 4px 8px;
  background: transparent;
  color: var(--cb-text-secondary);
  font-size: 12.5px;
  text-align: center;
}

.cs-bubble-text {
  margin: 0;
}

.cs-bubble-meta {
  margin: 4px 0 0;
  font-size: 11.5px;
  opacity: 0.75;
}

.cs-detail-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
}

.cs-detail-close {
  margin-left: auto;
}

.cs-reply {
  margin-top: 14px;
}

.cs-reply-input {
  width: 100%;
  min-height: 74px;
  padding: 10px 12px;
  border: 1px solid var(--cb-border, rgba(0, 0, 0, 0.12));
  border-radius: 8px;
  font: inherit;
  font-size: 13.5px;
  color: inherit;
  background: var(--base-white, #fff);
  resize: vertical;
  outline: none;
}

.cs-reply-input:focus {
  border-color: #07c160;
}

.cs-reply-actions {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-top: 8px;
}

.cs-note {
  margin: 14px 0 0;
  font-size: 12.5px;
  color: var(--cb-text-secondary);
}

.cs-sr {
  position: absolute;
  width: 1px;
  height: 1px;
  overflow: hidden;
  clip: rect(0 0 0 0);
  white-space: nowrap;
}
</style>
