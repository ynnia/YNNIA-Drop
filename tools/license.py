"""Binds a licence to one phone, or frees it.  ACTION=activate|release  SLOT=1..  DEVICE=XXXXX-XXXXX"""
import hashlib, json, os, re, sys
path = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'licenses.json')
data = json.load(open(path))
slot = next((x for x in data['licenses'] if str(x['id']) == os.environ['SLOT'].strip()), None)
if not slot:
    sys.exit('No such licence number')
if os.environ['ACTION'] == 'release':
    slot['device'] = ''
else:
    d = re.sub(r'[^A-Z0-9]', '', os.environ['DEVICE'].upper())
    if len(d) != 10:
        sys.exit('The device number must look like ABCDE-12345')
    h = hashlib.sha256(f'YNNIA-Drop|{d[:5]}-{d[5:]}'.encode()).hexdigest()
    if slot['device'] and slot['device'] != h:
        sys.exit('This licence already belongs to another phone. Release it first.')
    slot['device'] = h
with open(path, 'w') as f:
    json.dump(data, f, indent=2)
    f.write('\n')
print('Licence', slot['id'], 'active' if slot['device'] else 'free')
