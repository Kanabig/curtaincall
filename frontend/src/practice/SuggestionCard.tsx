import type { MyResult } from '../api/types'
import { suggestions } from './result'

export default function SuggestionCard({ result }: { result: MyResult }) {
  const items = suggestions(result)
  if (items.length === 0) return null
  return (
    <section className="card">
      <strong>다음에 해 볼 것</strong>
      <ul>{items.map((t) => <li key={t}>{t}</li>)}</ul>
    </section>
  )
}
