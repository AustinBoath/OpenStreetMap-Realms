from PIL import Image, ImageDraw
im=Image.new("RGBA",(256,256)); d=ImageDraw.Draw(im)
d.rounded_rectangle((8,8,248,248),radius=52,fill="#164e63")
d.ellipse((30,30,226,226),fill="#8ed1ed",outline="white",width=5)
d.polygon([(55,76),(89,48),(126,58),(137,89),(109,105),(120,139),(91,161),(68,129)],fill="#448b55")
d.polygon([(155,58),(191,72),(210,109),(184,123),(173,156),(143,143),(150,110),(131,88)],fill="#448b55")
d.arc((76,30,180,226),0,360,fill="#ffffff",width=3)
d.line((32,128,224,128),fill="white",width=3)
d.ellipse((151,151,231,231),fill="#f7b955",outline="white",width=5)
d.line((191,169,191,213),fill="#164e63",width=7)
d.line((169,191,213,191),fill="#164e63",width=7)
im.save("realms.ico",sizes=[(16,16),(32,32),(48,48),(64,64),(128,128),(256,256)])
im.save("dist/OpenStreetMap-Realms/realms.png") if __import__("os").path.isdir("dist/OpenStreetMap-Realms") else None
