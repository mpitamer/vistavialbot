"""Genera src/main/resources/municipios.tsv: municipios del INE con coordenadas, habitantes y otros nombres de Wikidata.

Uso: python -I generar.py <carpeta de descargar.ps1> <fichero de salida> [--lejos] [--incompleta]
Con --lejos lista los municipios a más de 120 km de la mediana de su provincia, para revisar sus coordenadas.
Antes de sustituir el fichero comprueba la lista: si la relación del INE parece incompleta o a algún municipio le faltan
las coordenadas, termina con error y deja el fichero anterior (con --incompleta se acepta que falten algunos).
"""
import csv
import collections
import os
import re
import sys

src, target = sys.argv[1], sys.argv[2]

PROVINCES = {
    '01': 'Álava', '02': 'Albacete', '03': 'Alicante', '04': 'Almería', '05': 'Ávila', '06': 'Badajoz',
    '07': 'Illes Balears', '08': 'Barcelona', '09': 'Burgos', '10': 'Cáceres', '11': 'Cádiz', '12': 'Castellón',
    '13': 'Ciudad Real', '14': 'Córdoba', '15': 'A Coruña', '16': 'Cuenca', '17': 'Girona', '18': 'Granada',
    '19': 'Guadalajara', '20': 'Gipuzkoa', '21': 'Huelva', '22': 'Huesca', '23': 'Jaén', '24': 'León',
    '25': 'Lleida', '26': 'La Rioja', '27': 'Lugo', '28': 'Madrid', '29': 'Málaga', '30': 'Murcia',
    '31': 'Navarra', '32': 'Ourense', '33': 'Asturias', '34': 'Palencia', '35': 'Las Palmas', '36': 'Pontevedra',
    '37': 'Salamanca', '38': 'Santa Cruz de Tenerife', '39': 'Cantabria', '40': 'Segovia', '41': 'Sevilla',
    '42': 'Soria', '43': 'Tarragona', '44': 'Teruel', '45': 'Toledo', '46': 'Valencia', '47': 'Valladolid',
    '48': 'Bizkaia', '49': 'Zamora', '50': 'Zaragoza', '51': 'Ceuta', '52': 'Melilla',
}


def read(name):
    with open(f'{src}/{name}', encoding='utf-8', newline='') as f:
        return list(csv.DictReader(f))


POINT = re.compile(r'Point\(([-\d.eE]+) ([-\d.eE]+)\)')

base = collections.defaultdict(lambda: {'ine': set(), 'coords': []})
for r in read('base.csv'):
    m = base[r['m']]
    if re.fullmatch(r'\d{5}', r['ine']):
        m['ine'].add(r['ine'])
    p = POINT.fullmatch(r['coord'])
    if p:
        m['coords'].append((float(p.group(2)), float(p.group(1))))

labels = collections.defaultdict(dict)
for r in read('labels.csv'):
    labels[r['m']][r['lang']] = r['label']
official = collections.defaultdict(set)
for r in read('official.csv'):
    official[r['m']].add(r['official'])
dissolved = {r['m'] for r in read('dissolved.csv')}
population_by_qid = {}
for r in read('population.csv'):
    try:
        population_by_qid[r['m']] = int(float(r['population']))
    except ValueError:
        pass
population = {}


def in_spain(lat, lon):
    return 27.5 <= lat <= 44.0 and -18.5 <= lon <= 4.5


rows, problems = {}, collections.Counter()
for qid, m in base.items():
    if qid in dissolved:
        problems['desaparecido'] += 1
        continue
    if len(m['ine']) != 1:
        problems['ine distinto de 1: ' + str(len(m['ine']))] += 1
        continue
    ine = next(iter(m['ine']))
    if ine[:2] not in PROVINCES:
        problems['provincia desconocida'] += 1
        continue
    coords = [c for c in m['coords'] if in_spain(*c)]
    if not coords:
        problems['sin coordenadas en España'] += 1
        continue
    lab = labels[qid]
    name = lab.get('es') or lab.get('ca') or lab.get('eu') or lab.get('gl') or next(iter(official[qid]), None)
    if not name:
        problems['sin nombre'] += 1
        continue
    # Nombre sin aclaraciones entre paréntesis («Mieres (Asturias)») para mostrarlo.
    name = re.sub(r'\s*\(.*\)$', '', name).strip()
    aliases = set()
    for value in list(lab.values()) + list(official[qid]):
        for part in re.split(r'\s*/\s*', value):  # «Donostia / San Sebastián»
            part = re.sub(r'\s*\(.*\)$', '', part).strip()
            if part:
                aliases.add(part)
    aliases.discard(name)
    lat, lon = coords[0]
    if ine in rows:
        problems['ine repetido: ' + ine] += 1
        continue
    population[ine] = population_by_qid.get(qid, 0)
    rows[ine] = (name, PROVINCES[ine[:2]], round(lat, 5), round(lon, 5), sorted(aliases))

# Relación oficial del INE (código y nombre): solo se conservan sus municipios, con su nombre oficial.
official_names = {}
with open(f'{src}/ine.tsv', encoding='utf-8') as f:
    for line in f:
        code, oname = line.rstrip('\n').split('\t')
        official_names[code] = oname


def natural(oname):
    """«Coruña, A» → «A Coruña»; «Rozas de Madrid, Las» → «Las Rozas de Madrid»."""
    return '/'.join(re.sub(r'^(.*), (\S+)$', lambda m: m.group(2) + ('' if m.group(2).endswith("'") else ' ')
                           + m.group(1), part.strip()) for part in oname.split('/'))


missing = sorted(set(official_names) - set(rows))
extra = sorted(set(rows) - set(official_names))
print('sin coordenadas en Wikidata:', [(c, official_names[c]) for c in missing])
print('no están en el INE (se descartan):', [(c, rows[c][0]) for c in extra])
if len(official_names) < 8000:
    sys.exit(f'ERROR: la relación del INE tiene {len(official_names)} municipios (se esperan más de 8.000)')
if missing and '--incompleta' not in sys.argv:
    sys.exit(f'ERROR: {len(missing)} municipios sin coordenadas en Wikidata; se conserva la lista anterior '
             '(repite la descarga o usa --incompleta)')
merged = {}
for code, oname in official_names.items():
    if code not in rows:
        continue
    name, province, lat, lon, aliases = rows[code]
    display = natural(oname)
    alias_set = set(aliases) | {name} | {p.strip() for p in display.split('/')}
    alias_set.discard(display)
    alias_set = {a for a in alias_set if not re.search(r", \S+$", a)}  # formato del INE («Rozas de Madrid, Las»)
    merged[code] = (display, province, lat, lon, sorted(alias_set))
rows = merged

# Coordenadas sospechosas: a más de 120 km de la mediana de su provincia (salvo islas y provincias extensas).
import math
import statistics
by_province = collections.defaultdict(list)
for code, r in rows.items():
    by_province[r[1]].append(r)
for province, rs in by_province.items():
    mlat = statistics.median(r[2] for r in rs)
    mlon = statistics.median(r[3] for r in rs)
    for r in rs:
        km = math.hypot((r[2] - mlat) * 111, (r[3] - mlon) * 111 * math.cos(math.radians(mlat)))
        if km > 120 and '--lejos' in sys.argv:
            print('lejos de su provincia:', r[0], province, r[2], r[3], round(km), 'km')

partial = target + '.tmp'
with open(partial, 'w', encoding='utf-8', newline='\n') as f:
    f.write('# Municipios de España: código INE, nombre oficial, provincia, latitud, longitud, habitantes y otros nombres (|).\n')
    f.write('# Fuentes: relación de municipios del INE (1-1-2026) y Wikidata (CC0) para coordenadas y otros nombres.\n')
    for ine in sorted(rows):
        name, province, lat, lon, aliases = rows[ine]
        f.write(f'{ine}\t{name}\t{province}\t{lat}\t{lon}\t{population.get(ine, 0)}\t{"|".join(aliases)}\n')
os.replace(partial, target)  # Solo se sustituye la lista cuando está completa y escrita.

per_province = collections.Counter(r[1] for r in rows.values())
print('municipios:', len(rows), '| problemas:', dict(problems))
print('sin habitantes:', sum(1 for c in rows if not population.get(c)))
print('provincias:', len(per_province), '| menos municipios:', per_province.most_common()[-4:])
for ine in ('28079', '20069', '15030'):
    print('ejemplo:', ine, rows.get(ine))
