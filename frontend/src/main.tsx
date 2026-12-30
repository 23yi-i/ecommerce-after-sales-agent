import { useEffect, useState } from 'react'
import { createRoot } from 'react-dom/client'
import './style.css'

type Order = { id: string; product: string; category: string; policyVersion: string; receivedAt: string }
type Clause = { id: string; title: string; text: string; version: string }
type Sale = { id: string; orderId: string; state: string; createdAt: string }
type Result = {
  thread: string; answer: string; citations: Clause[]; pending: boolean;
  draft?: { orderId: string; reason: string; opened: boolean };
  sale?: Sale; submission_error?: string; retrieval_mode?: string
}
type Turn = { question: string; text: string; progress: string; result?: Result }
const DRAFT = 'aftercare-draft'
const prompts = ['这件商品拆封后还能退吗？', '退货运费由谁承担？', '能退的话，帮我申请退货。']

async function request(path: string, token = '', data?: unknown) {
  const res = await fetch(path, {
    method: data === undefined ? 'GET' : 'POST',
    headers: { ...(token ? { Authorization: 'Bearer ' + token } : {}), 'Content-Type': 'application/json' },
    body: data === undefined ? undefined : JSON.stringify(data),
  })
  if (!res.ok) {
    const body = await res.json().catch(() => null)
    throw new Error(typeof body?.detail === 'string' ? body.detail : '请求失败（' + res.status + '）')
  }
  return res
}

async function readEvents(res: Response, callback: (event: string, data: any) => void) {
  if (!res.body) throw new Error('服务未返回内容。')
  const reader = res.body.getReader()
  const decoder = new TextDecoder()
  let buffer = ''
  let receivedResult = false
  try {
    for (;;) {
      const { value, done } = await reader.read()
      if (done) break
      buffer += decoder.decode(value, { stream: true }).replace(/\r/g, '')
      let boundary = buffer.indexOf('\n\n')
      while (boundary >= 0) {
        const frame = buffer.slice(0, boundary)
        buffer = buffer.slice(boundary + 2)
        const event = frame.match(/^event: (.+)$/m)?.[1]
        const data = frame.match(/^data: (.+)$/m)?.[1]
        if (event && data) {
          if (event === 'result') receivedResult = true
          callback(event, JSON.parse(data))
        }
        boundary = buffer.indexOf('\n\n')
      }
    }
    if (!receivedResult) throw new Error('连接已结束，请重试。')
  } finally {
    await reader.cancel().catch(() => {})
    reader.releaseLock()
  }
}

function restoreDraft(): Turn[] {
  try {
    const stored = localStorage.getItem(DRAFT)
    return stored ? [JSON.parse(stored)] : []
  } catch { return [] }
}

function App() {
  const [token, setToken] = useState('')
  const [orders, setOrders] = useState<Order[]>([])
  const [sales, setSales] = useState<Sale[]>([])
  const [orderId, setOrderId] = useState('')
  const [opened, setOpened] = useState(false)
  const [question, setQuestion] = useState('')
  const [turns, setTurns] = useState<Turn[]>(restoreDraft)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const order = orders.find(item => item.id === orderId)
  const pending = turns.some(turn => turn.result?.pending)

  async function refreshSales(auth: string) {
    setSales(await (await request('/api/after-sales', auth)).json())
  }

  async function login() {
    setError('')
    try {
      const session = await (await request('/api/demo-session', '', {})).json()
      const items: Order[] = await (await request('/api/orders', session.token)).json()
      setToken(session.token)
      setOrders(items)
      setOrderId(current => current || items[0]?.id || '')
      await refreshSales(session.token)
    } catch (e) {
      setError((e as Error).message)
    }
  }

  useEffect(() => { void login() }, [])

  async function ask(text: string) {
    const input = text.trim()
    if (!input || !orderId || busy || pending) return
    setBusy(true)
    setError('')
    setQuestion('')
    setTurns(items => [...items, { question: input, text: '', progress: '正在查询订单' }])
    const update = (fn: (turn: Turn) => Turn) => setTurns(items => [...items.slice(0, -1), fn(items[items.length - 1])])
    try {
      const response = await request('/agent/ask', token, { question: input, order_id: orderId, opened })
      await readEvents(response, (name, data) => {
        if (name === 'progress') update(turn => ({ ...turn, progress: data.message }))
        if (name === 'answer') update(turn => ({ ...turn, text: turn.text + data.text }))
        if (name === 'failure') throw new Error(data.detail)
        if (name === 'result') {
          const turn = { question: input, text: data.answer, progress: '', result: data }
          if (data.pending) localStorage.setItem(DRAFT, JSON.stringify(turn))
          update(() => turn)
        }
      })
    } catch (e) {
      update(turn => ({ ...turn, progress: '' }))
      setError((e as Error).message)
    } finally { setBusy(false) }
  }

  async function decide(thread: string, approved: boolean) {
    setBusy(true)
    setError('')
    try {
      const result: Result = await (await request('/agent/threads/' + thread + '/decision', token, { approved })).json()
      localStorage.removeItem(DRAFT)
      setTurns(items => items.map(turn => turn.result?.thread === thread
        ? { ...turn, result: { ...result, thread }, progress: !approved ? '已取消申请草稿' : '' } : turn))
      await refreshSales(token)
    } catch (e) { setError((e as Error).message) }
    finally { setBusy(false) }
  }

  return <div className="app">
    <header><div className="brand"><span className="logo" aria-hidden="true">↺</span><span>售后工作台</span></div><div className="session"><i /> 演示账户</div></header>
    <main>
      <div className="intro"><h1>需要什么售后帮助？</h1><p>查看订单适用的政策，或发起退货申请。</p></div>
      <div className="workspace">
        <section className="conversation" aria-label="售后对话">
          <div className="conversation-head"><span className="avatar" aria-hidden="true">✦</span><div><h2>售后助手</h2><p>基于订单和政策条款回答</p></div></div>
          <div className="history" aria-live="polite">
            {!turns.length && <div className="welcome"><p>选中订单后，可以从这些问题开始。</p><div className="prompts">
              {prompts.map(prompt => <button key={prompt} onClick={() => void ask(prompt)} disabled={!token || busy}>{prompt} <span>↗</span></button>)}
            </div></div>}
            {turns.map((turn, index) => <article key={index} className="turn">
              <div className="question">{turn.question}</div>
              <div className="answer">
                {turn.progress && <div className="progress">{turn.progress}</div>}
                {turn.text && <p>{turn.text}</p>}
                {!!turn.result?.citations?.length && <div className="citations"><div className="caption">政策依据 · {turn.result.retrieval_mode}</div>
                  {turn.result.citations.map(clause => <details key={clause.id}><summary>{clause.title}<span>{clause.id}</span></summary><p>{clause.text}</p></details>)}
                </div>}
                {turn.result?.pending && turn.result.draft && <div className="draft">
                  <h3>核对退货申请</h3><p>订单 {turn.result.draft.orderId} · {turn.result.draft.opened ? '已拆封' : '未拆封'}</p>
                  <p>申请原因：{turn.result.draft.reason}</p>
                  <div className="actions"><button disabled={busy || !token} onClick={() => void decide(turn.result!.thread, false)}>取消</button>
                    <button className="primary" disabled={busy || !token} onClick={() => void decide(turn.result!.thread, true)}>确认提交</button></div>
                </div>}
                {turn.result?.sale && <div className="notice">售后申请已提交，可在售后进度中查看。</div>}
                {turn.result?.submission_error && <div className="error">{turn.result.submission_error}</div>}
              </div>
            </article>)}
          </div>
          {error && <div className="error bar" role="alert">{error} <button onClick={() => void login()}>刷新会话</button></div>}
          <form onSubmit={event => { event.preventDefault(); void ask(question) }}>
            <label className="sr" htmlFor="question">输入售后问题</label>
            <textarea id="question" rows={2} value={question} onChange={event => setQuestion(event.target.value)} maxLength={500}
              placeholder={pending ? '请先确认或取消当前申请' : '输入你的售后问题…'} disabled={busy || pending} />
            <button className="primary" disabled={!question.trim() || !token || busy || pending}>发送 <span aria-hidden="true">↑</span></button>
          </form>
        </section>
        <aside>
          <section className="panel"><h2>咨询订单</h2><label htmlFor="order">选择订单</label>
            <select id="order" value={orderId} disabled={busy || pending} onChange={event => { setOrderId(event.target.value); setOpened(false) }}>
              {!orders.length && <option value="">暂无订单</option>}
              {orders.map(item => <option key={item.id} value={item.id}>{item.product} · {item.id}</option>)}
            </select>
            {order && <dl><div><dt>政策版本</dt><dd>{order.policyVersion}</dd></div><div><dt>签收日期</dt><dd>{order.receivedAt.slice(0, 10)}</dd></div></dl>}
            <label className="check"><input type="checkbox" checked={opened} disabled={busy || pending} onChange={event => setOpened(event.target.checked)} /> 商品已拆封</label>
          </section>
          <section className="panel"><div className="panel-heading"><h2>售后进度</h2><button disabled={!token} onClick={() => void refreshSales(token).catch(e => setError(e.message))}>刷新</button></div>
            {!sales.length && <p className="muted">暂无售后申请</p>}
            {sales.map(sale => <div className="sale" key={sale.id}><strong>{sale.orderId}</strong><span>{sale.state === 'SUBMITTED' ? '已提交' : sale.state}</span>
              <small title={sale.id}>申请号 {sale.id.slice(0, 8)}</small></div>)}
          </section>
        </aside>
      </div>
    </main>
  </div>
}

createRoot(document.getElementById('root')!).render(<App />)
