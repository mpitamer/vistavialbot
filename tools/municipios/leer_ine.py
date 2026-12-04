"""Extrae código y nombre de la relación de municipios del INE (diccionarioAA.xlsx) a un TSV.

Uso: python -I leer_ine.py <diccionarioAA.xlsx> <ine.tsv>
"""
import re
import sys
import zipfile

book = zipfile.ZipFile(sys.argv[1])
shared = [re.sub(r'<[^>]+>', '', si)
          for si in re.findall(r'<si>(.*?)</si>', book.read('xl/sharedStrings.xml').decode('utf-8'), re.S)]
sheet = book.read('xl/worksheets/sheet1.xml').decode('utf-8')
rows = []
for row in re.findall(r'<row[^>]*>(.*?)</row>', sheet, re.S):
    cells = []
    for attrs, body in re.findall(r'<c([^>]*?)(?:/>|>(.*?)</c>)', row, re.S):
        value = re.search(r'<v>(.*?)</v>', body or '')
        kind = re.search(r't="(\w+)"', attrs)
        text = value.group(1) if value else ''
        if kind and kind.group(1) == 's' and text:
            text = shared[int(text)]
        cells.append(text)
    rows.append(cells)

# Columnas: CODAUTO, CPRO, CMUN, DC, NOMBRE.
count = 0
with open(sys.argv[2], 'w', encoding='utf-8', newline='\n') as out:
    for r in rows:
        if len(r) >= 5 and re.fullmatch(r'\d{1,2}', r[1] or '') and re.fullmatch(r'\d{1,3}', r[2] or ''):
            out.write(f'{int(r[1]):02d}{int(r[2]):03d}\t{r[4]}\n')
            count += 1
print('municipios del INE:', count)
