// 장르 바로가기 아이콘. key는 catalog.ts의 장르 묶음, all은 전체 보기
const PATHS: Record<string, string> = {
  musical: 'M9 18V5l11-2v13 M3 18a3 3 0 1 0 6 0 3 3 0 1 0-6 0 M14 16a3 3 0 1 0 6 0 3 3 0 1 0-6 0',
  play: 'M4 4h16v6a8 8 0 0 1-16 0z M9 9h.01 M15 9h.01 M9 13.5c1.6 1.4 4.4 1.4 6 0',
  concert: 'M9 5a3 3 0 0 1 6 0v6a3 3 0 0 1-6 0z M5 11a7 7 0 0 0 14 0 M12 18v4 M8 22h8',
  classic: 'M5 4h14a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2z M8 4v9 M12 4v9 M16 4v9 M3 13h18',
  dance: 'M11 4a2 2 0 1 0 4 0 2 2 0 1 0-4 0 M13 7l-2 6 4 3v5 M11 13l-3 7 M12.5 9 18 7 M12 9 7 11',
  child: 'M12 3a6 6 0 0 0-6 6c0 4 6 8 6 8s6-4 6-8a6 6 0 0 0-6-6z M12 17c0 2-2 2-2 4',
  etc: 'M12 3l1.8 4.6L18 9l-4.2 1.4L12 15l-1.8-4.6L6 9l4.2-1.4z M18 15l.9 2.1L21 18l-2.1.9L18 21l-.9-2.1L15 18l2.1-.9z',
  all: 'M4 4h6v6H4z M14 4h6v6h-6z M4 14h6v6H4z M14 14h6v6h-6z',
}

export default function GenreIcon({ name }: { name: string }) {
  return (
    <svg aria-hidden="true" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round">
      <path d={PATHS[name]} />
    </svg>
  )
}
