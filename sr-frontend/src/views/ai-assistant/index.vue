<template>
  <div class="sr-ai-wrap" :class="{ compact }">
    <div class="sr-ai-header">
      <div>
        <div class="sr-ai-title">SmartRent AI 智能助手</div>
        <div class="sr-ai-sub">实时连接 PostgreSQL 业务库 · 7 个工具（房源/预约/账单/告警/政策知识库）</div>
      </div>
      <div class="sr-ai-actions">
        <el-button size="small" :loading="clearing" @click="handleClear">新建会话</el-button>
      </div>
    </div>

    <div class="sr-ai-prompts">
      <span
        v-for="p in quickPrompts"
        :key="p"
        class="sr-prompt-chip"
        @click="sendQuick(p)"
      >{{ p }}</span>
    </div>

    <div ref="msgBoxRef" class="sr-ai-messages">
      <div v-if="historyLoading" class="sr-ai-empty">
        正在加载您的历史会话...
      </div>
      <div v-else-if="messages.length === 0" class="sr-ai-empty">
        你可以直接问我：空置房源推荐、租金账单情况、水电门锁异常告警，或押金退还与报修 SLA 规范。
      </div>
      <div
        v-for="(m, idx) in messages"
        :key="idx"
        class="sr-msg-row"
        :class="m.role"
      >
        <div class="sr-msg-avatar">{{ m.role === 'user' ? '我' : 'AI' }}</div>
        <div class="sr-msg-bubble">
          <div
            v-if="m.role === 'assistant' && m.content"
            class="sr-msg-text sr-md"
            v-html="renderMarkdown(m.content)"
          />
          <div v-else class="sr-msg-text">{{ m.content || (loading && idx === messages.length - 1 ? '正在查询数据库并生成回复...' : '') }}</div>
        </div>
      </div>
    </div>

    <div class="sr-ai-input-bar">
      <el-input
        v-model="inputText"
        type="textarea"
        :rows="2"
        resize="none"
        placeholder="输入问题，按 Enter 发送（Shift+Enter 换行）..."
        @keydown.enter.exact.prevent="handleSend"
      />
      <el-button type="primary" color="#18181B" :loading="loading" @click="handleSend">发送</el-button>
    </div>
  </div>
</template>

<script setup>
import { ref, computed, watch, nextTick, onBeforeUnmount } from 'vue'
import { ElMessage } from 'element-plus'
import { getAiHistory, clearAiHistory, streamAiChat } from '@/api/ai'
import useUserStore from '@/store/modules/user'

const props = defineProps({
  scene: { type: String, default: 'admin' },
  compact: { type: Boolean, default: false }
})

const userStore = useUserStore()
const messages = ref([])
const inputText = ref('')
const loading = ref(false)
const clearing = ref(false)
const historyLoading = ref(false)
const msgBoxRef = ref(null)

let abortController = null
let historySeq = 0

// 按当前登录用户与使用场景隔离会话 ID，配合后端 user_id 隔离，避免跨角色串话
const convId = computed(() => {
  const uid = userStore.id || userStore.name || 'guest'
  return `${props.scene}-u${uid}`
})

const quickPrompts = computed(() =>
  props.scene === 'portal'
    ? [
        '帮我推荐滨河区或云湖新区 3000 元以内的整租房源',
        '正常到期退租押金几天退回？提前退租怎么算？',
        '看房预约的规则是什么？可以改期吗？',
        '紧急报修（比如门锁故障）多长时间内响应？'
      ]
    : [
        '总结一下平台当前的房源出租率与整体运营数据',
        '当前有哪些未处理的智能门锁或水电异常告警？',
        '查一下待审批的看房预约和未完成工单',
        '有哪些逾期或待支付的租金/水电账单？'
      ]
)

const abortActiveStream = () => {
  if (abortController) {
    abortController.abort()
    abortController = null
  }
  loading.value = false
}

const scrollToBottom = () => {
  nextTick(() => {
    if (msgBoxRef.value) {
      msgBoxRef.value.scrollTop = msgBoxRef.value.scrollHeight
    }
  })
}

const escapeHtml = (str) =>
  String(str)
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')

const formatInline = (line) =>
  escapeHtml(line)
    .replace(/\*\*(.+?)\*\*/g, '<strong>$1</strong>')
    .replace(/`([^`]+)`/g, '<code>$1</code>')

const renderMarkdown = (raw) => {
  const lines = String(raw || '').replace(/\r\n/g, '\n').split('\n')
  const out = []
  let inList = false
  let inTable = false

  const closeBlocks = () => {
    if (inList) { out.push('</ul>'); inList = false }
    if (inTable) { out.push('</tbody></table>'); inTable = false }
  }

  for (let i = 0; i < lines.length; i++) {
    const line = lines[i].trim()
    if (!line) {
      closeBlocks()
      continue
    }
    if (/^\|.*\|$/.test(line)) {
      if (inList) { out.push('</ul>'); inList = false }
      const cells = line.slice(1, -1).split('|').map(c => c.trim())
      if (cells.every(c => /^:?-{2,}:?$/.test(c))) continue
      if (!inTable) {
        inTable = true
        out.push('<table class="sr-md-table"><thead><tr>' + cells.map(c => `<th>${formatInline(c)}</th>`).join('') + '</tr></thead><tbody>')
      } else {
        out.push('<tr>' + cells.map(c => `<td>${formatInline(c)}</td>`).join('') + '</tr>')
      }
      continue
    }
    if (inTable) { out.push('</tbody></table>'); inTable = false }

    const hMatch = line.match(/^(#{1,4})\s+(.*)$/)
    if (hMatch) {
      closeBlocks()
      const level = Math.min(hMatch[1].length + 1, 5)
      out.push(`<h${level} class="sr-md-h">${formatInline(hMatch[2])}</h${level}>`)
      continue
    }
    if (/^[-*•]\s+/.test(line)) {
      if (!inList) { out.push('<ul class="sr-md-ul">'); inList = true }
      out.push(`<li>${formatInline(line.replace(/^[-*•]\s+/, ''))}</li>`)
      continue
    }
    if (/^\d+\.\s+/.test(line)) {
      if (!inList) { out.push('<ul class="sr-md-ul">'); inList = true }
      out.push(`<li>${formatInline(line)}</li>`)
      continue
    }
    closeBlocks()
    if (/^>\s*/.test(line)) {
      out.push(`<blockquote class="sr-md-quote">${formatInline(line.replace(/^>\s*/, ''))}</blockquote>`)
    } else {
      out.push(`<p class="sr-md-p">${formatInline(line)}</p>`)
    }
  }
  closeBlocks()
  return out.join('')
}

const loadHistory = async () => {
  const seq = ++historySeq
  if (!userStore.token) {
    messages.value = []
    historyLoading.value = false
    return
  }
  if (!userStore.id && !userStore.name) {
    return
  }
  historyLoading.value = true
  try {
    const res = await getAiHistory(convId.value)
    if (seq !== historySeq) return
    const rows = Array.isArray(res.data) ? res.data : []
    messages.value = rows.map(item => ({ role: item.role, content: item.content }))
    scrollToBottom()
  } catch {
    if (seq !== historySeq) return
    messages.value = []
  } finally {
    if (seq === historySeq) {
      historyLoading.value = false
    }
  }
}

const sendQuick = (text) => {
  if (loading.value) return
  inputText.value = text
  handleSend()
}

const handleSend = async () => {
  const q = inputText.value.trim()
  if (!q || loading.value) return
  if (!userStore.token) {
    ElMessage.warning('请先登录后再使用 AI 智能助手')
    return
  }
  const activeConvId = convId.value
  inputText.value = ''
  messages.value.push({ role: 'user', content: q })
  const historyPayload = messages.value.slice(-10).map(m => ({ role: m.role, content: m.content }))
  messages.value.push({ role: 'assistant', content: '' })
  const aiIdx = messages.value.length - 1
  loading.value = true
  scrollToBottom()

  abortController = new AbortController()
  const currentController = abortController

  await streamAiChat({
    conversationId: activeConvId,
    scene: props.scene,
    messages: historyPayload,
    signal: currentController.signal,
    onChunk: (chunk) => {
      if (currentController.signal.aborted || !messages.value[aiIdx]) return
      messages.value[aiIdx].content += chunk
      scrollToBottom()
    },
    onDone: () => {
      if (abortController === currentController) {
        abortController = null
      }
      loading.value = false
      if (messages.value[aiIdx] && !messages.value[aiIdx].content) {
        messages.value[aiIdx].content = '已完成请求，但模型未返回内容，请检查 DASHSCOPE_API_KEY 配置或重试。'
      }
      scrollToBottom()
    },
    onError: (err) => {
      if (abortController === currentController) {
        abortController = null
      }
      loading.value = false
      if (messages.value[aiIdx]) {
        messages.value[aiIdx].content = `调用异常：${err.message || err}`
      }
      scrollToBottom()
    }
  })
}

const handleClear = async () => {
  abortActiveStream()
  historySeq++
  if (!userStore.token) {
    messages.value = []
    ElMessage.success('已开启新会话')
    return
  }
  clearing.value = true
  try {
    await clearAiHistory(convId.value)
    messages.value = []
    ElMessage.success('已开启新会话')
  } finally {
    clearing.value = false
  }
}

watch(
  [() => userStore.token, () => userStore.id, () => userStore.name, () => props.scene],
  () => {
    abortActiveStream()
    loadHistory()
  },
  { immediate: true }
)

onBeforeUnmount(() => {
  abortActiveStream()
})
</script>

<style scoped>
.sr-ai-wrap {
  display: flex;
  flex-direction: column;
  height: calc(100vh - 120px);
  background: #FAF9F6;
  border: 1px solid #E8E5DF;
  border-radius: 16px;
  padding: 20px;
}
.sr-ai-wrap.compact {
  height: calc(100vh - 96px);
  border: none;
  border-radius: 0;
  padding: 12px;
}
.sr-ai-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding-bottom: 12px;
  border-bottom: 1px solid #E8E5DF;
}
.sr-ai-title { font-size: 17px; font-weight: 700; color: #18181B; }
.sr-ai-sub { font-size: 12px; color: #8B8982; margin-top: 2px; }
.sr-ai-prompts {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin: 12px 0;
}
.sr-prompt-chip {
  font-size: 12px;
  color: #52525B;
  background: #FFFFFF;
  border: 1px solid #E8E5DF;
  border-radius: 999px;
  padding: 6px 12px;
  cursor: pointer;
  transition: all 0.18s;
}
.sr-prompt-chip:hover {
  border-color: #B85D43;
  color: #B85D43;
  background: #F8ECE8;
}
.sr-ai-messages {
  flex: 1;
  overflow-y: auto;
  padding: 8px 4px;
  display: flex;
  flex-direction: column;
  gap: 14px;
}
.sr-ai-empty {
  text-align: center;
  color: #8B8982;
  font-size: 13px;
  margin: auto 24px;
}
.sr-msg-row { display: flex; gap: 10px; align-items: flex-start; }
.sr-msg-row.user { flex-direction: row-reverse; }
.sr-msg-avatar {
  width: 30px; height: 30px; border-radius: 50%;
  display: flex; align-items: center; justify-content: center;
  font-size: 12px; font-weight: 600; flex-shrink: 0;
  background: #18181B; color: #FFF;
}
.sr-msg-row.user .sr-msg-avatar { background: #B85D43; }
.sr-msg-bubble {
  max-width: 78%;
  background: #FFFFFF;
  border: 1px solid #E8E5DF;
  border-radius: 14px;
  padding: 10px 14px;
  font-size: 14px;
  line-height: 1.65;
  color: #18181B;
  white-space: pre-wrap;
  word-break: break-word;
}
.sr-msg-row.user .sr-msg-bubble {
  background: #18181B;
  border-color: #18181B;
  color: #FFFFFF;
}
.sr-md {
  white-space: normal;
}
.sr-md :deep(.sr-md-h) {
  margin: 8px 0 4px;
  font-size: 14px;
  font-weight: 700;
  color: #18181B;
}
.sr-md :deep(.sr-md-h:first-child) {
  margin-top: 0;
}
.sr-md :deep(.sr-md-p) {
  margin: 4px 0;
}
.sr-md :deep(.sr-md-ul) {
  margin: 4px 0 6px;
  padding-left: 18px;
}
.sr-md :deep(.sr-md-ul li) {
  margin: 2px 0;
}
.sr-md :deep(.sr-md-quote) {
  margin: 6px 0;
  padding: 6px 10px;
  border-left: 3px solid #B85D43;
  background: #FAF9F6;
  color: #52525B;
  font-size: 13px;
}
.sr-md :deep(.sr-md-table) {
  width: 100%;
  border-collapse: collapse;
  margin: 6px 0;
  font-size: 12px;
}
.sr-md :deep(.sr-md-table th),
.sr-md :deep(.sr-md-table td) {
  border: 1px solid #E8E5DF;
  padding: 5px 8px;
  text-align: left;
}
.sr-md :deep(.sr-md-table th) {
  background: #F4F2EC;
  font-weight: 600;
}
.sr-md :deep(code) {
  background: #F4F2EC;
  padding: 1px 5px;
  border-radius: 4px;
  font-size: 12px;
}
.sr-ai-input-bar {
  display: flex;
  gap: 10px;
  margin-top: 12px;
  align-items: flex-end;
}
</style>
