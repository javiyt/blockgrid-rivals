"""Verifica las rutas de prueba de la campaña con Python 3, sin dependencias."""
import json
from pathlib import Path
src=Path(__file__).parent
campaign=json.loads((src/'campaign.json').read_text())
sol=json.loads((src/'solutions.json').read_text())
assert len(campaign['levels'])==len(sol)==24
def verify(level):
    board=[list(row) for row in level['board']]
    assert len(board)==8 and all(len(row)==8 for row in board)
    pieces=set()
    lines=gems=0
    trace=sol[level['id']]
    for turn,(slot,r,c) in enumerate(trace):
        if turn%3==0:pieces={0,1,2}
        assert slot in pieces
        pieces.remove(slot)
        piece=campaign['shapes'][level['trays'][turn//3][slot]]
        for y,row in enumerate(piece.split('/')):
            for x,ch in enumerate(row):
                if ch!='X':continue
                assert 0<=r+y<8 and 0<=c+x<8 and board[r+y][c+x]=='.'
                board[r+y][c+x]='X'
        rows=[i for i in range(8) if '.' not in board[i]]
        cols=[j for j in range(8) if all(row[j]!='.' for row in board)]
        lines+=len(rows)+len(cols)
        for i in range(8):
            for j in range(8):
                if i in rows or j in cols:
                    gems+=board[i][j]=='*'
                    board[i][j]='.'
        won=(lines>=level['goalLines'] and gems>=level['goalGems'])
        assert won==(turn+1==len(trace)),(level['id'],turn)
    assert len(trace)>0
    return len(trace)
if __name__=='__main__':
    if not __debug__:raise SystemExit('Ejecuta sin -O para habilitar las comprobaciones')
    total=sum(verify(l) for l in campaign['levels'])
    print('24 niveles resueltos,',total,'colocaciones comprobadas')
