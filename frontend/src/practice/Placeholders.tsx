// 대기실·라운드·결과 화면이 들어올 자리. 경로와 이동만 먼저 고정한다.
function Placeholder({ title }: { title: string }) {
  return <p className="hint">{title} 화면을 준비하고 있어요.</p>
}

export const LobbyPage = () => <Placeholder title="대기실" />
export const RoundPage = () => <Placeholder title="라운드" />
export const ResultPage = () => <Placeholder title="결과" />
