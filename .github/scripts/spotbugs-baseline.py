#!/usr/bin/env python3
# Usage: spotbugs-baseline.py <out.xml> <report.xml> [<report.xml> ...]   (called by spotbugs.sh baseline)
# The union of the findings in SpotBugs XML reports, cut down to what -excludeBugs matches on: each finding's type and its class, method,
# field and local annotations (SpotBugs recomputes the instance hash from them, so they must stay). Messages, source lines and the run
# summary are dropped, which keeps the baseline small and free of line numbers.
import sys
import xml.etree.ElementTree as ET

KEEP = {'Class', 'Method', 'Field', 'LocalVariable', 'Type', 'Int', 'String', 'Property'}
seen = set()
for f in sys.argv[2:]:
    for b in ET.parse(f).getroot().findall('BugInstance'):
        for child in list(b):
            if child.tag not in KEEP:
                b.remove(child)
            else:
                for sub in list(child):
                    if sub.tag in ('SourceLine', 'Message'):
                        child.remove(sub)
        for attr in ('instanceOccurrenceNum', 'instanceOccurrenceMax', 'cweid'):
            b.attrib.pop(attr, None)
        seen.add(ET.tostring(b, encoding='unicode').strip())
root = ET.Element('BugCollection', {'version': '4.10.5', 'sequence': '0', 'timestamp': '0', 'analysisTimestamp': '0', 'release': ''})
ET.SubElement(root, 'Project', {'projectName': 'ashigaru-desktop'})
for text in sorted(seen):
    root.append(ET.fromstring(text))
ET.indent(root)
with open(sys.argv[1], 'w', encoding='utf-8') as out:
    out.write('<?xml version="1.0" encoding="UTF-8"?>\n')
    out.write('<!-- SpotBugs baseline for security.yaml: the findings already in the code (rank 1-14, medium confidence and up), which do not\n')
    out.write('     fail the check; any other does. Regenerate with "bash .github/scripts/spotbugs.sh baseline" and review the diff: a finding\n')
    out.write('     should only be added on purpose. -->\n')
    out.write(ET.tostring(root, encoding='unicode') + '\n')
print(len(seen), 'findings in the baseline')
